"""Shared sync ZIP corpus. Optional validator commands receive paths and print one boolean per path."""
import io
import pathlib
import shlex
import struct
import subprocess
import sys
import tempfile
import warnings
import zipfile

ROOT = pathlib.Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "server"))
from sync import valid_scheme


class Pipe(io.BytesIO):
    def seek(self, *args):
        raise io.UnsupportedOperation()


def pack(names, method=8, stream=False):
    out = Pipe() if stream else io.BytesIO()
    with warnings.catch_warnings(), zipfile.ZipFile(out, "w", method) as z:
        warnings.simplefilter("ignore", UserWarning)
        for name in names:
            z.writestr(name, b"" if name.endswith("/") else b"abc" * 12000)
        z.comment = b"Fuxi"
    return out.getvalue()


def fixtures():
    normal = pack(["a"])
    stored = pack(["a"], 0)
    pipe = pack(["a"], stream=True)
    yield "compressed", normal, True
    yield "stored", stored, True
    yield "descriptor", pipe, True
    yield "unicode", pack(["词库/", "词库/拼音.yaml", "b"]), True
    invalid = bytearray(normal)
    invalid[30] = invalid[normal.index(b"PK\x01\x02")+46] = 255
    yield "invalid-utf8", bytes(invalid), False
    yield "header", normal[:4], False
    yield "no-directory", normal[:normal.index(b"PK\x01\x02")], False
    yield "short-comment", normal[:-1], False
    yield "trailing", normal+b"x", False
    yield "empty", pack([]), False
    yield "folders", pack(["d/"]), False
    yield "duplicate", pack(["a","a"]), False
    for i, name in enumerate(["../a", "/a", "a//b", "C:/a", "x\\y", "x/./b", "a"*301]):
        yield "path"+str(i), pack([name]), False
    central = normal.index(b"PK\x01\x02")
    # Keep directory, lengths and CRC consistent while breaking only the DEFLATE boundary.
    for delta in (-1, 1):
        altered = bytearray(normal[:central+min(0,delta)] + b"x"*max(0,delta) + normal[central:])
        size = central-31+delta
        struct.pack_into("<I", altered, 18, size)
        struct.pack_into("<I", altered, central+delta+20, size)
        struct.pack_into("<I", altered, altered.index(b"PK\x05\x06")+16, central+delta)
        yield "deflate-boundary"+str(delta), bytes(altered), False
    for label, data, offset in [
        ("stored-crc",stored,31), ("deflate",normal,32), ("name",normal,30),
        ("central-crc",normal,central+16), ("local-offset",normal,central+42),
        ("descriptor-crc",pipe,pipe.index(b"PK\x07\x08")+4),
        ("disk",normal,central+34), ("encryption",normal,6)]:
        altered = bytearray(data)
        altered[offset] ^= 1
        yield label, bytes(altered), False
    for length in (1,192*1024*1024+1):
        altered = bytearray(normal)
        for at in (22,central+24):
            struct.pack_into("<I",altered,at,length)
        yield "length"+str(length), bytes(altered), False


if __name__ == "__main__":
    with tempfile.TemporaryDirectory() as directory:
        cases = list(fixtures())
        paths = []
        for label, data, valid in cases:
            assert valid_scheme(data) == valid, label
            path = pathlib.Path(directory)/label
            path.write_bytes(data)
            paths.append(path)
        for cmd in sys.argv[1:]:
            lines = subprocess.check_output(shlex.split(cmd)+paths,text=True).lower().splitlines()
            assert len(lines)==len(cases), lines
            for (label, _, valid), result in zip(cases,lines):
                assert result==str(valid).lower(), (label, result)
        print(len(cases), "ZIP fixtures passed on server and", len(sys.argv)-1, "clients")
