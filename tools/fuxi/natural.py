"""Build a 自然码 index that points at existing FXP1 words and weights."""
from functools import lru_cache
from itertools import product
from pathlib import Path
import re
import struct

# White Frost rime_frost_double_pinyin.schema.yaml, speller/algebra.
rules = [
    ("^([aoe])(ng)?$", r"\1\1\2"),
    ("iu$", "Q"), ("[iu]a$", "W"), ("[uv]an$", "R"), ("[uv]e$", "T"),
    ("ing$|uai$", "Y"), ("^sh", "U"), ("^ch", "I"), ("^zh", "V"),
    ("uo$", "O"), ("[uv]n$", "P"), ("(.)i?ong$", r"\1S"), ("[iu]ang$", "D"),
    ("(.)en$", r"\1F"), ("(.)eng$", r"\1G"), ("(.)ang$", r"\1H"),
    ("ian$", "M"), ("(.)an$", r"\1J"), ("iao$", "C"), ("(.)ao$", r"\1K"),
    ("(.)ai$", r"\1L"), ("(.)ei$", r"\1Z"), ("ie$", "X"), ("ui$", "V"),
    ("(.)ou$", r"\1B"), ("in$", "N")
]


@lru_cache(maxsize=None)
def syllable(original):
    if original == "xx":
        return []
    variants = {original}
    if re.fullmatch("[jqxy]u", original):
        variants.add(original[0] + "v")
    if re.fullmatch("[aoe][ioun]", original):
        variants.add(original[0] + original)
    result = set()
    for spelling in variants:
        for pattern, sub in rules:
            spelling = re.sub(pattern, sub, spelling)
        if len(spelling) == 2:
            result.add(spelling.lower())
    return sorted(result)


def build(raw):
    data = (raw / "fuxi_pinyin.fxd").read_bytes()
    tag, count = struct.unpack_from("<4sI", data)
    assert tag == b"FXP1"
    pool = 8 + count * 12
    rows = []
    for i in range(count):
        offset, score, size, correction, length = struct.unpack_from("<IfBBH", data, 8+i*12)
        code = data[pool+offset:pool+offset+size]
        if correction or (b"`" not in code and length > 4):
            continue
        # Multi-syllable words have a separate explicit syllable-boundary row.
        if b"`" not in code and len(data[pool+offset+size:pool+offset+size+length].decode()) != 1:
            continue
        for keys in product(*(syllable(s) for s in code.decode().split("`"))):
            rows.append(("".join(keys).encode(), i))
    rows.sort()
    keys = bytearray()
    with (raw / "fuxi_natural.fxd").open("wb") as out:
        out.write(struct.pack("<4sI", b"FXZ1", len(rows)))
        for code, i in rows:
            out.write(struct.pack("<II", len(keys), i))
            keys.extend(code)
        out.write(keys)
    print("自然码",len(rows))


if __name__ == "__main__":
    assert "nihk" == syllable("ni")[0] + syllable("hao")[0]
    assert "vs" in syllable("zhong") and "go" in syllable("guo")
    assert set(syllable("ai")) == {"ai", "al"} and syllable("ang") == ["ah"]
    build(Path(__file__).resolve().parents[2] / "app/src/main/res/raw")
