"""Compile local Rime dictionaries to the TSV format read by the Fuxi trie."""

import argparse
import hashlib
import json
import math
from pathlib import Path
import re
import shutil
import struct
import tempfile


def rows(content):
    header, _, body = content.partition("\n...\n")
    version = re.search(r"^version:\s*(.+)$", header, re.M)
    for line in body.splitlines():
        if not line or line.startswith("#"):
            continue
        fields = line.split("\t")
        if len(fields) < 2 or not fields[0] or not fields[1]:
            continue
        try:
            weight = float(fields[2].removesuffix("%")) if len(fields) > 2 and fields[2] else 1
        except ValueError:
            weight = 1
        yield fields[0], fields[1], max(0, weight), version[1].strip('"\' ') if version else "unknown"


def entries(scheme, word, code, weight, source):
    if scheme == "english":
        if re.fullmatch(r"[A-Za-z0-9]+", code):
            yield code, "english", 0.59 * len(code) - 3.0 + 0.10 * math.log1p(weight)
        return

    if scheme == "wubi86":
        if re.fullmatch(r"[a-z]+", code):
            short = len(code) < 4
            # The source weight is the primary signal, mirroring Rime's by_weight.
            # The negative base keeps multi-character runs from outscoring real words.
            yield code, "short" if short else "full", (
                1.0 * math.log1p(weight) - 4.6 - (0.4 if short else 0)
            )
        return

    syllables = code.replace("ü", "v").split()
    if not syllables or any(not re.fullmatch(r"[a-z]+", s) for s in syllables):
        return
    correction = source.name.startswith("corrections.")
    score = 0.31 * math.log1p(weight) + 0.44 * len(syllables) - 4.8
    score += min(0.30 * sum(map(len, syllables)), 3.6)
    score += 0.90 * (len(syllables) - 1)
    variants = [syllables, [s.replace("ue", "ve", 1) if s in ("nue", "lue") else s for s in syllables],
                [s.replace("ve", "ue", 1) if s in ("nve", "lve") else s for s in syllables]]
    for variant in sorted({tuple(v) for v in variants}):
        yield "".join(variant), "correction" if correction else "full", score - 2.0 * correction
        if len(variant) > 1 and not correction:
            yield "`".join(variant), "full", score + 0.2
    if len(syllables) > 1 and not correction:
        # Initial-only codes are intentionally not generated: they collide with real
        # Wubi codes and produce guesses the user did not ask for.
        return



def write_index(dest, dictionary):
    # FXP1: count, sorted fixed-size records, then UTF-8 strings. No pointers.
    pool = bytearray()
    dest.write(struct.pack("<4sI", b"FXP1", len(dictionary)))
    for code, word, kind in sorted(dictionary):
        key, text = code.encode(), word.encode()
        score = dictionary[code, word, kind]
        if len(key) > 255 or len(text) > 65535:
            raise ValueError("拼音索引超限：编码最长 255 字节，词条最长 65535 字节")
        dest.write(struct.pack("<IfBBH", len(pool), score, len(key),
                               int(kind == "correction"), len(text)))
        pool.extend(key)
        pool.extend(text)
    dest.write(pool)


def _compile_sources(output, archive, english, frost):
    sources = {
        "wubi86": [archive / "vendor/wubi86-jidian/wubi86_jidian.dict.yaml"],
        "pinyin": [frost / "cn_dicts" / f"{name}.dict.yaml" for name in
                   ("8105", "41448", "GB18030-2022", "base", "ext", "others", "corrections")],
        "english": [english],
    }
    output.mkdir(parents=True, exist_ok=True)
    manifest = {}
    for scheme, paths in sources.items():
        dictionary = {}
        records = []
        for path in paths:
            contents = path.read_bytes()
            version = "unknown"
            code_order = {}
            for word, code, weight, version in rows(contents.decode("utf-8-sig").replace("\r\n", "\n")):
                for key, kind, score in entries(scheme, word, code, weight, path):
                    if scheme == "wubi86":
                        rank = code_order.get(key, 0)
                        code_order[key] = rank + 1
                        score -= 0.03 * rank / (rank + 1)
                    identity = key, word, kind
                    if identity not in dictionary or score > dictionary[identity]:
                        dictionary[identity] = score
            records.append({"file": path.name, "version": version,
                            "sha256": hashlib.sha256(contents).hexdigest()})
        if not dictionary:
            raise ValueError(f"词库无有效记录：{scheme}")
        if scheme == "pinyin":
            compiled = output / "fuxi_pinyin.fxd"
            with compiled.open("wb") as dest:
                write_index(dest, dictionary)
        else:
            compiled = output / f"fuxi_{scheme}.tsv"
            temporary = compiled.with_suffix(".tmp")
            with temporary.open("w", encoding="utf-8", newline="\n") as dest:
                for (code, word, kind), score in sorted(dictionary.items()):
                    dest.write(f"{code}\t{word}\t{kind}\t{score:.5f}\n")
            temporary.replace(compiled)
        manifest[scheme] = {"sources": records, "entries": len(dictionary),
                            "sha256": hashlib.sha256(compiled.read_bytes()).hexdigest()}
        print(f"{scheme}: {len(dictionary):,} entries", flush=True)
    return manifest


def compile_all(output, archive, english, frost):
    from natural import build
    output.mkdir(parents=True, exist_ok=True)
    manifest = Path(__file__).with_name("manifest.json")
    # Natural stores row references into the matching Pinyin index. Stage the
    # entire generation before touching live files, even on separate volumes.
    with tempfile.TemporaryDirectory(dir=output) as raw, tempfile.TemporaryDirectory(dir=manifest.parent) as meta:
        stage = Path(raw)
        records = _compile_sources(stage, archive, english, frost)
        build(stage)
        pending = Path(meta) / manifest.name
        pending.write_text(json.dumps(records, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
        names = ("fuxi_english.tsv", "fuxi_natural.fxd", "fuxi_pinyin.fxd", "fuxi_wubi86.tsv")
        files = [(stage / name, output / name) for name in names] + [(pending, manifest)]
        # The manifest is installed last, so only raw files need rollback.
        backup = Path(tempfile.mkdtemp(prefix=".previous-", dir=output))
        installed = []
        keep = False
        try:
            for name in names:
                if (output / name).exists():
                    shutil.copy2(output / name, backup / name)
            for src, target in files:
                src.replace(target)
                installed.append(target)
        except OSError as error:
            for target in reversed(installed):
                try:
                    old = backup / target.name
                    if old.exists():
                        old.replace(target)
                    else:
                        target.unlink()
                except OSError:
                    keep = True
            if keep:
                raise OSError(f"词库回滚未完成，已保留备份：{backup}") from error
            raise
        finally:
            if not keep:
                shutil.rmtree(backup)



if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("archive", type=Path)
    parser.add_argument("english", type=Path)
    parser.add_argument("frost", type=Path)
    args = parser.parse_args()
    compile_all(Path(__file__).resolve().parents[2] / "app/src/main/res/raw", args.archive, args.english, args.frost)
