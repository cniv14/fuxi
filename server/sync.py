"""WSGI application. Bind only to loopback behind the TLS/rate-limiting proxy."""
import base64
import getpass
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


def application(env, start):
    def reply(status, data=b"", rev=0):
        start(f"{status} {HTTPStatus(status).phrase}", [
            ("Content-Type", "application/octet-stream"), ("Cache-Control", "no-store"),
            ("Content-Length", str(len(data))), ("X-Revision", str(rev))])
        return [data]

    match = re.fullmatch(r"/v1/(account|words|scheme|clip)", env["PATH_INFO"])
    if not match:
        return reply(404)
    slot = match[1]
    with closing(sqlite3.connect(DB, timeout=15)) as db, db:
        user = authenticate(db, env.get("HTTP_AUTHORIZATION", ""))
        if not user:
            return reply(401)
        method = env["REQUEST_METHOD"]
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
        if len(data) != size or (slot == "scheme" and not data.startswith(b"PK\x03\x04")):
            return reply(400)
        # No decryption, archive extraction or interpretation of client files.
        db.execute("BEGIN IMMEDIATE")
        row = db.execute("SELECT rev FROM objects WHERE owner=? AND slot=?", (user, slot)).fetchone()
        rev = row[0] if row else 0
        if slot == "words" and env.get("HTTP_X_REVISION") != str(rev):
            return reply(409)
        db.execute("INSERT OR REPLACE INTO objects VALUES (?,?,?,?)", (user, slot, rev+1, data))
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
