"""Offline creator CLI for Glass API 1/2. No third-party dependencies or code execution."""
import argparse
import binascii
import hashlib
import json
import math
from pathlib import Path
import re
import stat
import struct
import sys
import zipfile
import zlib

ROOT = Path(__file__).resolve().parents[2]
DOC = ROOT / "docs/packs"
SOURCE = ROOT / "app/src/main/java/cn/fuxi/input/fuxi"
MB = 1024 * 1024
NAME = re.compile(r"[a-z0-9][a-z0-9_-]{0,47}\.(json|png|jpg|mp4|html|css|js|wav)")
RULE = re.compile(r'fx\.on\("(press|release|show|resize|theme|compose|idle)","(pulse|ring|spark)"(?:,([1-9][0-9]{2,3}),([1-9][0-9]?|100))?\);')


def require(ok, message):
    if not ok:
        raise ValueError(message)


def unique(pairs):
    out = {}
    for key, value in pairs:
        require(key not in out, f"duplicate JSON key {key!r}")
        out[key] = value
    return out


def schema_check(doc, schema):
    """Interpret only the keywords used by the two trusted, local Glass schemas."""
    def check(value, rule, loc):
        if "$ref" in rule:
            check(value, schema["$defs"][rule["$ref"].split("/")[-1]], loc)
            return
        for kind in ("anyOf", "oneOf"):
            if kind not in rule:
                continue
            errors = []
            for choice in rule[kind]:
                try:
                    check(value, choice, loc)
                except ValueError as exc:
                    errors.append(str(exc))
            hits = len(rule[kind]) - len(errors)
            if not hits or (kind == "oneOf" and hits != 1):
                raise ValueError(f"{loc}: {kind} failed: " + " | ".join(errors)[:800])
        actual = {bool:"boolean", str:"string", dict:"object", list:"array", int:"integer", float:"number"}.get(type(value))
        expected = rule.get("type")
        require(actual and (not expected or expected == actual or
                            (expected == "number" and actual == "integer")), f"{loc}: expected {expected}")
        if "const" in rule:
            require(value == rule["const"] and type(value) is type(rule["const"]), f"{loc}: expected {rule['const']!r}")
        if "enum" in rule:
            require(value in rule["enum"], f"{loc}: expected one of {rule['enum']}")
        if isinstance(value, dict):
            require(len(value) >= rule.get("minProperties", 0), f"{loc}: empty object")
            for name, required in rule.get("dependentRequired", {}).items():
                if name in value:
                    require(all(k in value for k in required), f"{loc}: {name} requires {required}")
            for key in rule.get("required", []):
                require(key in value, f"{loc}: missing {key}")
            for key, item in value.items():
                if "propertyNames" in rule:
                    check(key, rule["propertyNames"], f"{loc}.{key}")
                sub = rule.get("properties", {}).get(key, rule.get("additionalProperties", True))
                require(sub is not False, f"{loc}: unknown field {key!r}")
                if sub is not True:
                    check(item, sub, f"{loc}.{key}")
        elif isinstance(value, list):
            require(rule.get("minItems",0) <= len(value) <= rule.get("maxItems",32768), f"{loc}: invalid item count")
            if "items" in rule:
                for i, item in enumerate(value):
                    check(item, rule["items"], f"{loc}[{i}]")
        elif isinstance(value, str) and "pattern" in rule:
            require(re.fullmatch(rule["pattern"], value), f"{loc}: invalid value {value!r}")
        elif isinstance(value, (float, int)):
            require((-1e308 <= value <= 1e308) and math.isfinite(value) and
                    rule.get("minimum",value) <= value <= rule.get("maximum",value), f"{loc}: outside allowed range")
    check(doc, schema, "pack")


def read_files(source):
    require(not source.is_symlink(), "symlink source rejected")
    files = {}
    left = 32 * MB

    def add(name, size, stream):
        nonlocal left
        require(NAME.fullmatch(name) and name not in files, f"invalid or duplicate filename {name!r}")
        limit = {"mp4":32*MB, "png":6*MB, "jpg":6*MB}.get(name.split(".")[-1], 32768)
        require(0 < size <= min(left, limit), f"{name}: invalid or excessive size")
        data = stream.read(size+1)
        require(len(data) == size, f"{name}: truncated or changed")
        files[name] = data
        left -= size

    if source.is_dir():
        for path in source.iterdir():
            require(len(files)<12 and not path.is_symlink() and path.is_file(), f"invalid entry or too many files: {path}")
            with path.open("rb") as stream:
                add(path.name, path.stat().st_size, stream)
    else:
        require(source.is_file() and source.stat().st_size<=34*MB, "expected directory or ZIP <=34 MiB")
        with source.open("rb") as raw:
            require(raw.read(4)==b"PK\x03\x04", "invalid ZIP local header")
            raw.seek(max(0,source.stat().st_size-65557))
            tail=raw.read(65557)
            end=tail.rfind(b"PK\x05\x06")
            require(end>=0 and len(tail)-end>=22, "missing ZIP directory")
            disk, start, local, count, length, offset, comment=struct.unpack_from("<4H2IH",tail,end+4)
            require(disk==start==0 and local==count and 1<=count<=12 and length<=4*MB and
                    len(tail)-end==22+comment and offset+length+22+comment==source.stat().st_size,
                    "invalid ZIP directory, multi-disk archive or more than 12 entries")
        with zipfile.ZipFile(source) as z:
            require(len(z.infolist())==count, "ZIP directory count mismatch")
            for entry in z.infolist():
                require(entry.orig_filename==entry.filename and not entry.flag_bits & 1 and
                        stat.S_IFMT(entry.external_attr>>16) in (0,stat.S_IFREG) and
                        entry.compress_type in (zipfile.ZIP_STORED,zipfile.ZIP_DEFLATED), "unsafe ZIP entry")
                with z.open(entry) as stream:
                    add(entry.filename, entry.file_size, stream)
                require(binascii.crc32(files[entry.filename])==entry.CRC, "ZIP CRC mismatch")
    require("pack.json" in files, "pack.json must be at archive root")
    return files


def png(data, icon):
    require(data.startswith(b"\x89PNG\r\n\x1a\n"), "invalid PNG signature")
    i, pixels = 8, 0
    while i+12<=len(data):
        n, kind=struct.unpack_from(">I4s",data,i)
        end=i+8+n
        require(end+4<=len(data) and binascii.crc32(data[i+4:end])==struct.unpack_from(">I",data,end)[0],
                "truncated PNG or bad chunk CRC")
        if i==8:
            require(kind==b"IHDR" and n==13, "missing PNG header")
            w,h=struct.unpack_from(">II",data,i+8)
            maximum=128 if icon else 4096
            require(0<w<=maximum and 0<h<=maximum and w*h<=6000000, "invalid PNG dimensions")
        if kind==b"IDAT":
            pixels+=n
        i=end+4
        if kind==b"IEND":
            require(pixels and n==0 and i==len(data), "empty PNG or trailing data")
            return
    raise ValueError("missing PNG end")


def studio(data):
    # Parse only the container. Never run a supplied script in the tool.
    html=data.decode("utf-8")
    def block(tag):
        start,end=f"<{tag}>",f"</{tag}>"
        require(html.count(start)==1 and end in html and html.index(start)<html.index(end), f"invalid {tag} block")
        return html.split(start,1)[1].split(end,1)[0].strip()
    css=block("style")
    require(css.startswith(":root{") and css.endswith("}"),"expected :root color variables")
    names=set()
    for row in css[6:-1].strip().removesuffix(";").split(";"):
        key,sep,value=row.partition(":")
        key=key.strip()
        require(sep and re.fullmatch("--[a-z][a-z0-9-]{0,23}",key) and key not in names and
                len(names)<24 and re.fullmatch("#[a-fA-F0-9]{6}",value.strip()),"invalid color variable")
        names.add(key)
    require(block("script"),"empty script")


def validate(files):
    doc=json.loads(files["pack.json"].decode("utf-8"),object_pairs_hook=unique)
    require(isinstance(doc,dict) and type(doc.get("api")) is int and doc["api"] in (1,2), "expected api 1 or 2")
    schema=DOC/("pack.schema.json" if doc["api"]==1 else "pack2.schema.json")
    schema_check(doc,json.loads(schema.read_text(encoding="utf-8")))
    for rows in ("motions","taps"):
        names=[x["name"] for x in doc.get("feedback",{}).get(rows,[])]
        require(len(set(names))==len(names),f"duplicate feedback.{rows} name")
    seen={}
    for o in doc.get("controls",[]):
        ident,kind=o["id"],o["type"]
        require(ident not in seen and ("visibleIf" not in o or seen.get(o["visibleIf"])=="switch"),"duplicate or invalid dependency")
        seen[ident]=kind
        fields=set(o)&{"choices","min","max","step"}
        require(fields==({"min","max","step"} if kind=="slider" else set() if kind=="switch" else {"choices"}),"invalid control fields")
        lo,hi,step=o.get("min",0),o.get("max",len(o.get("choices",[0,1]))-1),o.get("step",1)
        require(lo<hi and step and not (hi-lo)%step and lo<=o["default"]<=hi and not (o["default"]-lo)%step,"invalid control range")
        require(all(c.isprintable() for c in [o["label"],*o.get("choices",[])] + ([o["help"]] if o.get("help") else [])),"invalid control text")
        if kind=="color":
            require(all(re.fullmatch("#[a-fA-F0-9]{6}",v) for v in o["choices"]),"invalid color")
        require(kind=={"enabled":"switch","duration":"slider","tint":"color","motion":"enum"}.get(ident,kind),"invalid effect binding")
        if ident=="duration": require(100<=lo<hi<=900,"duration outside limits")
        if ident=="motion": require(hi==1,"motion requires two choices")
    names=[t["name"] for t in doc.get("themes",[])]
    require(len(names)==len(set(names)), "duplicate theme name")
    require("defaultTheme" not in doc or doc["defaultTheme"] in names,"unknown default theme")
    pages=dict(doc.get("pages",{}))
    if "layout" in doc:
        require("full" not in pages,"duplicate layout and pages.full")
        pages["full"]=doc["layout"]
    for target,page in pages.items():
        if "rows" not in page:
            continue
        taps={k if isinstance(k,str) else k["tap"] for r in page["rows"] for k in r["keys"]}
        required={"123"," ","⌫","↵"}
        if target=="numbers":
            required=set("0123456789")|{"ABC","⌫","↵"}
        if target=="minimal26":
            required.update("abcdefghijklmnopqrstuvwxyz")
        if target=="minimal9":
            required.update("letters:"+s for s in "abc def ghi jkl mno pqrs tuv wxyz".split())
        require(required<=taps,f"{target}: missing taps {sorted(required-taps)}")
    used={"pack.json"}

    def asset(name):
        require(name in files and name not in used, f"missing or conflicting asset {name!r}")
        used.add(name)
        return files[name]

    for slot in ("base","surface","overlay","stamp","tap"):
        media=doc.get("media",{})
        if slot not in media:
            continue
        raw=asset(media[slot])
        require(0<len(raw)<=32768, "portable asset too large")
        if slot=="stamp":
            png(raw,True)
        if slot=="tap":
            require(len(raw)>=46 and len(raw)%2==0,"truncated PCM")
            rate=struct.unpack_from("<I",raw,24)[0]
            size=len(raw)-44
            require(8000<=rate<=48000 and size<=rate and raw[:44]==struct.pack(
                "<4sI8sIHHIIHH4sI",b"RIFF",size+36,b"WAVEfmt ",16,1,1,rate,rate*2,2,16,b"data",size),
                "expected canonical mono PCM16, up to 500 ms")
    icons=set()
    for part in ("keys","pattern"):
        icons.update(doc.get(part,{}).get("icons",{}).values())
    for name in icons:
        data=asset(name)
        require(len(data)<=65536, f"{name}: icon exceeds 64 KiB")
        png(data,True)
    if "keyHtml" in doc:
        template=asset(doc["keyHtml"]["src"])
        if doc["keyHtml"].get("engine")=="studio":
            studio(template)
        else:
            role="PANEL_HASH" if "panel" in doc["keyHtml"] else "KEY_HASH"
            approved=re.search(role+r'="([a-f0-9]{64})"',(SOURCE/"ReviewedWall.kt").read_text(encoding="utf-8"))
            require(approved and hashlib.sha256(template).hexdigest()==approved[1],"unreviewed key template")
    bg=doc.get("background",{})
    kind=bg.get("type")
    if "src" in bg:
        data=asset(bg["src"])
        if kind=="studio":
            studio(data)
        elif kind=="html":
            if "assetPath" in bg:
                suffix={"color":".txt","theme":".json","image":".png"}[bg.get("assetKind","color")]
                require(bg["assetPath"].endswith(suffix),"assetPath extension does not match assetKind")
            approved=re.findall(r'^\s*"([a-f0-9]{64})"',(SOURCE/"ReviewedWall.kt").read_text(encoding="utf-8"),re.M)
            require(hashlib.sha256(data).hexdigest() in approved,"unreviewed H5 document")
        elif kind=="video":
            pos,boxes=0,set()
            while pos+8<=len(data):
                n,tag=struct.unpack_from(">I4s",data,pos)
                if not pos:
                    require(tag==b"ftyp","MP4 must start with ftyp")
                header=8
                if n==1:
                    header=16
                    n=struct.unpack_from(">Q",data,pos+8)[0]
                elif n==0:
                    n=len(data)-pos
                require(header<=n<=len(data)-pos,"invalid MP4 box size")
                if n>header:
                    boxes.add(tag)
                pos+=n
            require(pos==len(data) and {b"ftyp",b"moov",b"mdat"}<=boxes,"incomplete MP4")
        elif bg["src"].endswith(".png"):
            png(data,False)
        else:
            require(data.startswith(b"\xff\xd8\xff") and b"\xff\xda" in data and data.endswith(b"\xff\xd9"),"incomplete JPEG")
    if kind=="canvas":
        require(asset(bg["html"]).decode().strip()=='<canvas id="fx"></canvas>',"expected fx canvas")
        require(re.fullmatch(r":root\{--base:#[a-fA-F0-9]{6};--accent:#[a-fA-F0-9]{6};\}",asset(bg["css"]).decode().strip()),"invalid canvas palette")
    script=bg.get("feedback",bg).get("js")
    if script:
        seen=set()
        for i,line in enumerate(asset(script).decode().replace("\r\n","\n").replace("\r","\n").removesuffix("\n").split("\n"),1):
            match=RULE.fullmatch(line.strip())
            require(match and match[1] not in seen and 120<=int(match[3] or 650)<=3000 and 5<=int(match[4] or 55)<=100,
                    f"{script}:{i}: invalid or repeated visual event")
            seen.add(match[1])
    require(set(files)==used, f"unreferenced files {sorted(set(files)-used)}")
    return doc


def pack(files, output):
    validate(files)
    with output.open("xb") as raw:
        try:
            with zipfile.ZipFile(raw,"w") as z:
                for name in sorted(files):
                    entry=zipfile.ZipInfo(name,(1980,1,1,0,0,0))
                    entry.create_system=3
                    entry.external_attr=0o100644<<16
                    z.writestr(entry,files[name],compress_type=zipfile.ZIP_STORED)
        except BaseException:
            raw.close()
            output.unlink()
            raise


def main():
    cli=argparse.ArgumentParser(description=__doc__)
    cli.add_argument("command",choices=["validate","pack","unpack"])
    cli.add_argument("source",type=Path)
    cli.add_argument("output",nargs="?",type=Path)
    args=cli.parse_args()
    if (args.command!="validate") != bool(args.output):
        cli.error("pack/unpack require a new output path, validate takes only source")
    try:
        files=read_files(args.source)
        doc=validate(files)
        if args.output:
            require(not args.source.is_dir() or args.output.resolve().parent!=args.source.resolve(),"put output outside source")
            if args.command=="unpack":
                args.output.mkdir()
                for name,data in files.items():
                    with (args.output/name).open("xb") as f:
                        f.write(data)
            else:
                pack(files,args.output)
        print(f"OK API {doc['api']} {doc['id']}-{doc['version']} ({len(files)} files)")
    except (OSError,ValueError,RuntimeError,RecursionError,zipfile.BadZipFile,struct.error,zlib.error,EOFError) as exc:
        cli.error(str(exc))


if __name__=="__main__":
    main()
