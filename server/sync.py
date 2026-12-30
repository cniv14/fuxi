"""WSGI application. Bind only to loopback behind the TLS/rate-limiting proxy."""
import base64
import getpass
import struct
import zlib
import hashlib
import hmac
import os
import re
import sqlite3
import sys
from contextlib import closing
from http import HTTPStatus

DB = os.environ.get("FUXI_DB", "/var/lib/fuxi/cloud.sqlite")
LIMIT = 32 * 1024 * 1024
NAME = re.compile(r"[a-zA-Z0-9_.-]{1,64}")


def valid_config(data):
    """Mirror BackupArchive.open framing. Only the client can authenticate the payload."""
    if not data.startswith(b"FUXIBK01"):
        return False
    offset = 40  # magic, salt, archive id
    for index in range(65536):  # includes the mandatory final empty block
        if len(data) - offset < 32:
            return False
        size = struct.unpack_from(">I", data, offset)[0]
        if size > 256 * 1024:
            return False
        offset += 32 + size  # length, IV, encrypted bytes and tag
        if size == 0:
            return index > 0 and offset == len(data)
    return False


def valid_scheme(data):
    """Check a bounded, single-volume classic ZIP before starting a write transaction."""
    end = data.rfind(b"PK\x05\x06", max(0, len(data) - 65557))
    if end < 0 or len(data) - end < 22:
        return False
    disk, start, n, count, size, pos, comment = struct.unpack_from("<4H2IH", data, end+4)
    if (disk or start or not 1 <= n == count <= 1500 or pos+size != end
            or end+22+comment != len(data)):
        return False
    directory = pos
    names, entries = set(), []
    total = 0
    try:
        for _ in range(count):
            if data[pos:pos+4] != b"PK\x01\x02":
                return False
            flags, method, crc, packed, length, nl, extra, note, volume, local = struct.unpack_from(
                "<HH4xIII4H6xI", data, pos+8)
            raw = data[pos+46:pos+46+nl]
            pos += 46+nl+extra+note
            total += length
            if (pos > end or volume or flags & ~0x80e or method not in (0, 8)
                    or total > 192*1024*1024 or not 1 <= nl <= 1200):
                return False
            name = raw.decode("utf-8")
            if (len(name)>300 or name in names or "\\" in name or ":" in name or "\x00" in name
                    or any(p in ("", ".", "..") for p in name.removesuffix("/").split("/"))
                    or name.endswith("/") and length):
                return False
            names.add(name)
            entries.append((local, raw, flags, method, crc, packed, length))
        if pos != end or not total:
            return False
        cursor = 0
        for local, raw, flags, method, crc, packed, length in sorted(entries):
            if local != cursor or data[local:local+4] != b"PK\x03\x04":
                return False
            f, m, c, p, size, nl, extra = struct.unpack_from("<HH4xIIIHH", data, local+6)
            offset = local+30+nl+extra
            cursor = offset+packed
            if (cursor > directory or (f,m) != (flags,method) or raw != data[local+30:local+30+nl]):
                return False
            if flags & 8:
                if data[cursor:cursor+4] == b"PK\x07\x08":
                    cursor += 4
                c,p,size = struct.unpack_from("<III", data, cursor)
                cursor += 12
            if (c,p,size) != (crc,packed,length):
                return False
            contents = memoryview(data)[offset:offset+packed]
            if method == 0:
                if packed != length or zlib.crc32(contents) != crc:
                    return False
                continue
            decoder = zlib.decompressobj(-15)
            actual = checksum = 0
            for at in range(0, packed, 16384):
                chunk = contents[at:at+16384]
                while chunk:
                    block = decoder.decompress(chunk, 65536)
                    actual += len(block)
                    if actual > length or decoder.unused_data:
                        return False
                    checksum = zlib.crc32(block,checksum)
                    chunk = decoder.unconsumed_tail
            if not decoder.eof or actual != length or checksum != crc:
                return False
        return cursor == directory
    except (struct.error, UnicodeError, zlib.error):
        return False


def password_hash(password, salt):
    return hashlib.scrypt(password, salt=salt, n=2**15, r=8, p=3, maxmem=64*1024*1024)


def account(name, password):
    if not NAME.fullmatch(name) or not 12 <= len(password) <= 1024:
        raise ValueError("Invalid account or password length")
    salt = os.urandom(16)
    with closing(sqlite3.connect(DB)) as db, db:
        db.execute("CREATE TABLE IF NOT EXISTS users(name TEXT PRIMARY KEY,salt BLOB,hash BLOB)")
        db.execute("""CREATE TABLE IF NOT EXISTS objects(
            owner TEXT, slot TEXT, rev INTEGER, data BLOB, PRIMARY KEY(owner,slot))""")
        db.execute("INSERT OR REPLACE INTO users VALUES (?,?,?)",
                   (name, salt, password_hash(password, salt)))


def authenticate(db, header):
    if not header.startswith("Basic ") or len(header) > 1600:
        return None
    try:
        raw = base64.b64decode(header[6:], validate=True)
        user, password = raw.split(b":", 1)
        name = user.decode("ascii")
    except ValueError:
        return None
    if not NAME.fullmatch(name):
        return None
    row = db.execute("SELECT salt,hash FROM users WHERE name=?", (name,)).fetchone()
    digest = password_hash(password, row[0] if row else bytes(16))
    return name if row and hmac.compare_digest(row[1], digest) else None


# The clients already have a validated FXSYNC1 snapshot. Its header identifies
# the common base, even after restoring a backup or switching sync folders.
def checksum(body):
    value = 14695981039346656037
    for b in body:
        value = ((value ^ b) * 1099511628211) & 0xffffffffffffffff
    return b"FXSYNC1 " + str(value).encode()


def rows(body):
    result = {}
    for line in body.split(b"\n"):
        if not line:
            continue
        fields = line.split(b"\t")
        key = tuple(fields[:3])
        if (not 8 <= len(fields) <= 72 or len(line) > 4096 or key in result or len(result) >= 200000 or
                fields[0] not in (b"pinyin", b"english", b"wubi86") or
                not re.fullmatch(rb"[a-zA-Z0-9`]{1,64}", fields[1]) or
                not 1 <= len(fields[2]) <= 256 or re.search(rb"[\x00-\x1f\x7f]",fields[2])):
            raise ValueError
        fields[2].decode()
        # Match the decimal fields emitted by the shared native serializer.
        # Python int() also accepts whitespace, signs and digit separators.
        if (not re.fullmatch(rb"0|[1-9][0-9]{0,9}", fields[3]) or
                fields[4] not in (b"0", b"1") or
                not re.fullmatch(rb"0|-?[1-9]|100", fields[5])):
            raise ValueError
        count, custom, level = map(int, fields[3:6])
        if not (0 <= count <= 10**9 and custom in (0,1) and (count or not custom)
                and (-9 <= level <= 9 or level == 100) and (not level or fields[7]!=b"0")):
            raise ValueError
        if not all(re.fullmatch(rb"0|[0-9]{13}[a-f0-9]{32}",v) for v in fields[6:8]):
            raise ValueError
        counters = fields[8:]
        if (len(counters)>64 or len({v[:32] for v in counters}) != len(counters)
                or any(not re.fullmatch(rb"[a-f0-9]{32}:[1-9][0-9]{0,9}",v) for v in counters)
                or sum(int(v[33:]) for v in counters)!=count):
            raise ValueError
        result[key] = line
    return result


def valid_words(data):
    header, sep, body = data.partition(b"\n")
    if not sep or header != checksum(body) or body.startswith(b"\n") or b"\n\n" in body:
        return False
    try:
        rows(body)
        return True
    except ValueError:
        return False


def snapshot(lines):
    body = b"".join(line+b"\n" for line in lines)
    return checksum(body)+b"\n"+body


def delta(db,user,method,base,data,reply):
    db.execute("CREATE TABLE IF NOT EXISTS versions(owner TEXT, rev INTEGER, header TEXT, PRIMARY KEY(owner,rev))")
    db.execute("CREATE TABLE IF NOT EXISTS changes(owner TEXT, k BLOB, rev INTEGER, line BLOB, PRIMARY KEY(owner,k))")
    db.execute("BEGIN IMMEDIATE")
    row = db.execute("SELECT rev FROM objects WHERE owner=? AND slot='words'",(user,)).fetchone()
    rev = row[0] if row else 0
    indexed = db.execute("SELECT header FROM versions WHERE owner=? AND rev=?",(user,rev)).fetchone() if row else None
    if method=="GET" and indexed:
        if indexed[0]==base:
            return reply(200,b"1\n",rev)
        match=db.execute("SELECT max(rev) FROM versions WHERE owner=? AND header=?",(user,base)).fetchone()[0]
        if match is not None:
            # The index belongs to this revision. Avoid fetching the full words BLOB.
            diff=db.execute("SELECT line FROM changes WHERE owner=? AND rev>? ORDER BY k",(user,match))
            return reply(200,b"1\n"+snapshot(v[0] for v in diff),rev)
    old = db.execute("SELECT data FROM objects WHERE owner=? AND slot='words'",(user,)).fetchone()[0] if row else b""
    header,_,body = old.partition(b"\n")
    # An older client may have replaced the full snapshot since the last delta.
    if row and not indexed:
        if header!=checksum(body):
            return reply(422)
        parsed=rows(body)
        db.execute("DELETE FROM versions WHERE owner=?",(user,))
        db.execute("DELETE FROM changes WHERE owner=?",(user,))
        db.executemany("INSERT INTO changes VALUES(?,?,?,?)",((user,b"\t".join(k),rev,v) for k,v in parsed.items()))
        db.execute("INSERT INTO versions VALUES(?,?,?)",(user,rev,header.decode()))
    if method=="GET":
        # A newly indexed legacy snapshot has no earlier retained revisions.
        return reply(200,b"1\n" if row and header.decode()==base else b"0\n"+old,rev)
    if base!=str(rev):
        return reply(409)
    expected,_,patch=data.partition(b"\n")
    updates=rows(patch)
    merged=rows(body)
    merged.update(updates)
    if len(merged)>200000:
        return reply(413)
    packet=snapshot(merged[k] for k in sorted(merged))
    if len(packet)>LIMIT:
        return reply(413)
    if packet.partition(b"\n")[0]!=expected:
        return reply(422)
    if packet==old:
        return reply(200,rev=rev)
    rev+=1
    db.executemany("INSERT OR REPLACE INTO changes VALUES(?,?,?,?)",
                   ((user,b"\t".join(k),rev,v) for k,v in updates.items()))
    db.execute("INSERT OR REPLACE INTO objects VALUES(?,'words',?,?)",(user,rev,packet))
    db.execute("INSERT INTO versions VALUES(?,?,?)",(user,rev,expected.decode()))
    db.execute("DELETE FROM versions WHERE owner=? AND rev<=?",(user,rev-256))
    db.commit()
    return reply(200,rev=rev)


def application(env, start):
    def reply(status, data=b"", rev=0, stamp=None):
        start(f"{status} {HTTPStatus(status).phrase}", [
            ("Content-Type", "application/octet-stream"), ("Cache-Control", "no-store"),
            ("Content-Length", str(len(data))), ("X-Revision", str(rev))]+([("X-Fuxi-Clip", stamp)] if stamp else []))
        return [data]

    match = re.fullmatch(r"/v1/(account|words|scheme|config|clip|delta)", env["PATH_INFO"])
    if not match:
        return reply(404)
    slot = match[1]
    with closing(sqlite3.connect(DB, timeout=15)) as db, db:
        user = authenticate(db, env.get("HTTP_AUTHORIZATION", ""))
        if not user:
            return reply(401)
        method = env["REQUEST_METHOD"]
        version=env.get("HTTP_X_REVISION")
        if method=="GET" and slot=="delta":
            try:
                return delta(db,user,method,version,None,reply)
            except ValueError:
                db.rollback()
                return reply(422)
        if method == "GET" and slot == "clip":
            # One SQLite snapshot even if another device replaces the pair mid-read.
            row = db.execute("""SELECT c.data,c.rev,m.data FROM objects c
                LEFT JOIN objects m ON m.owner=c.owner AND m.slot='clip_info' AND m.rev=c.rev
                WHERE c.owner=? AND c.slot=?""", (user, slot)).fetchone()
            if row and version == str(row[1]):
                return reply(200,rev=row[1])
            return reply(200,*row) if row else reply(200)
        if method == "GET":
            row = db.execute("SELECT data,rev FROM objects WHERE owner=? AND slot=?",
                             (user, slot)).fetchone()
            return reply(200, *row) if row else reply(200)
        if method != "PUT" or slot == "account":
            return reply(405)
        try:
            size = int(env["CONTENT_LENGTH"])
        except (ValueError, KeyError, TypeError):
            return reply(411)
        if not 0 < size <= LIMIT or (slot == "clip" and not 29 <= size <= 65564):
            return reply(413)
        data = env["wsgi.input"].read(size)
        if len(data) != size or (slot == "scheme" and not valid_scheme(data)):
            return reply(400)
        if slot=="delta":
            try:
                return delta(db,user,method,version,data,reply)
            except ValueError:
                db.rollback()
                return reply(422)
        stamp=env.get("HTTP_X_FUXI_CLIP","")
        if slot=="clip" and stamp and not re.fullmatch(r"[A-Za-z0-9+/]{1,1022}={0,2}",stamp):
            return reply(400)
        if slot=="config" and not valid_config(data):
            return reply(400)
        # Validate modern snapshots before taking the SQLite writer lock.
        modern = slot == "words" and data.startswith(b"FXSYNC1")
        invalid = modern and not valid_words(data)
        # No archive entries are written to disk or executed.
        db.execute("BEGIN IMMEDIATE")
        row = db.execute("SELECT rev FROM objects WHERE owner=? AND slot=?", (user, slot)).fetchone()
        rev = row[0] if row else 0
        if (slot=="words" or slot=="clip" and version is not None) and version!=str(rev):
            return reply(409)
        if slot == "words":
            # Keep opaque legacy accounts working, but a broken magic header
            # must not downgrade a native snapshot to opaque bytes.
            if invalid or (row and not modern and db.execute(
                    "SELECT 1 FROM objects WHERE owner=? AND slot='words' AND substr(data,1,8)=?",
                    (user,b"FXSYNC1 ")).fetchone()):
                return reply(422)
        db.execute("INSERT OR REPLACE INTO objects VALUES (?,?,?,?)", (user, slot, rev+1, data))
        if slot=="clip":
            db.execute("DELETE FROM objects WHERE owner=? AND slot='clip_info'",(user,))
            if stamp:
                db.execute("INSERT INTO objects VALUES(?,'clip_info',?,?)",(user,rev+1,stamp))
        db.commit()
        return reply(200, rev=rev+1)


if __name__ == "__main__":
    os.umask(0o077)
    if len(sys.argv) != 2 or not NAME.fullmatch(sys.argv[1]):
        sys.exit("Usage: python3 sync.py USER")
    password = getpass.getpass("Login password (12+ bytes): ")
    if password != getpass.getpass("Confirm: "):
        sys.exit("Passwords do not match")
    account(sys.argv[1], password.encode())
