import base64
import io
import sqlite3
from contextlib import closing
import tempfile
import unittest
from unittest.mock import patch as replace_attr
import zipfile
import sync


def archive(name="rime/测试.schema.yaml", method=zipfile.ZIP_DEFLATED, streaming=False):
    class Sink(io.BytesIO):
        def seek(self,*args):
            raise io.UnsupportedOperation()
    out = Sink() if streaming else io.BytesIO()
    with zipfile.ZipFile(out, "w", method) as z:
        z.comment = b"sample"
        z.writestr("rime/", b"")
        z.writestr(name, b"scheme-source" * 20000)
    return out.getvalue()


class SyncTest(unittest.TestCase):
    def test_scheme_structure(self):
        for method in (zipfile.ZIP_STORED, zipfile.ZIP_DEFLATED):
            for streaming in (False,True):
                self.assertTrue(sync.valid_scheme(archive(method=method,streaming=streaming)))
        data=archive()
        bad_crc=archive(method=zipfile.ZIP_STORED).replace(b"scheme-source",b"broken-source",1)
        for damaged in (b"PK\x03\x04",data[:-3],data+b"x",data[:25],bad_crc,
                        data.replace(b"rime/",b"oops/",1),archive("../bad.yaml"),
                        archive("/absolute"),archive("C:/bad"),archive("rime/./bad")):
            self.assertFalse(sync.valid_scheme(damaged))

    def test_native_decimal_fields(self):
        device = b"a"*32
        fields = [b"english", b"a", b"A", b"10", b"1", b"-9", b"0",
                  b"1700000000000"+device, device+b":10"]
        for level in (b"-9", b"0", b"9", b"100"):
            fields[5] = level
            self.assertEqual(len(sync.rows(b"\t".join(fields))), 1)
        for index, value in ((3, b"+10"), (3, b"1_0"), (3, b" 10"), (4, b"+1"),
                             (5, b"0100"), (5, b"100 "), (5, b"+9")):
            bad = fields.copy()
            bad[index] = value
            with self.subTest(index=index, value=value), self.assertRaises(ValueError):
                sync.rows(b"\t".join(bad))

    def test_indexed_delta_skips_full_blob(self):
        with closing(sqlite3.connect(":memory:")) as db:
            db.execute("CREATE TABLE objects(owner,slot,rev,data,PRIMARY KEY(owner,slot))")
            def request(method, base, data=None):
                with db:
                    return sync.delta(db,"alice",method,base,data,lambda status,data=b"",rev=0:(status,data,rev))
            first = b"english\ta\tA\t0\t0\t0\t0\t0"
            second = b"english\tb\tB\t0\t0\t0\t0\t0"
            one, two = sync.snapshot([first]), sync.snapshot([first,second])
            self.assertEqual(request("PUT","0",one)[0], 200)
            self.assertEqual(request("PUT","1",two.partition(b"\n")[0]+b"\n"+second+b"\n")[0], 200)
            trace = []
            db.set_trace_callback(trace.append)
            base = one.partition(b"\n")[0].decode()
            self.assertEqual(request("GET",base), (200,b"1\n"+sync.snapshot([second]),2))
            self.assertFalse(any("SELECT DATA FROM OBJECTS" in sql.upper() for sql in trace))
            self.assertEqual(request("GET","0"), (200,b"0\n"+two,2))
            # A legacy full upload must invalidate the index even for a known base.
            with db:
                db.execute("UPDATE objects SET rev=3,data=?",(one,))
            self.assertEqual(request("GET",two.partition(b"\n")[0].decode()), (200,b"0\n"+one,3))

    def test_round_trip(self):
        with tempfile.TemporaryDirectory() as temp:
            sync.DB = temp + "/db"
            for name in ("alice","bob"):
                sync.account(name,b"test-password")
            def call(slot, status=200, body=None, user="alice", rev=None, stamp=""):
                env = dict(PATH_INFO="/v1/"+slot, REQUEST_METHOD="GET" if body is None else "PUT",
                           HTTP_AUTHORIZATION="Basic "+base64.b64encode((user+":test-password").encode()).decode(),
                           CONTENT_LENGTH=str(len(body or b"")), HTTP_X_REVISION=rev,HTTP_X_FUXI_CLIP=stamp)
                env["wsgi.input"] = io.BytesIO(body or b"")
                def check(code, headers):
                    self.assertEqual(int(code[:3]), status)
                    self.stamp = dict(headers).get("X-Fuxi-Clip")
                    self.version = dict(headers)["X-Revision"]
                return b"".join(sync.application(env,check))
            # Both clients probe this route without sending credentials.
            def probe(code, headers):
                self.assertEqual(code, "401 Unauthorized")
                self.assertEqual(dict(headers)["X-Revision"], "0")
            self.assertEqual(sync.application(dict(PATH_INFO="/v1/account", REQUEST_METHOD="GET"),probe),[b""])
            call("account",401,user="unknown")
            call("account")
            call("words",body=b"one",rev="0")
            call("words",409,b"stale",rev="0")
            self.assertEqual(call("words"),b"one")
            self.assertEqual(self.version,"1")
            self.assertFalse(call("words",user="bob"))
            good=archive()
            call("scheme",body=good)
            for bad in (b"PK\x03\x04zip",good[:-9],archive("../bad")):
                call("scheme",400,bad)
            self.assertEqual(call("scheme"),good)
            self.assertEqual(self.version,"1")
            call("clip",413,b"short")
            packet=bytes.fromhex("00"*12+"cea7403d4d606b6e074ec5d3baf39d18d0d1c8a799996bf0265b98b5d48ab919")
            call("config",400,b"PK plain zip")
            # Synthetic opaque blocks with the same framing as BackupArchive.seal.
            header = b"FUXIBK01" + bytes(32)
            def block(size):
                return size.to_bytes(4,"big") + bytes(28+size)
            config_packet = header + block(262144) + block(43) + block(0)
            call("config",body=config_packet)
            for malformed in (header[:8], header, header+block(0), config_packet[:-32],
                              config_packet[:-1], config_packet+b"x", header+block(262145)+block(0),
                              header+b"\xff"*4+bytes(32), header+block(1)*65536+block(0)):
                call("config",400,malformed)
            self.assertEqual(call("config"),config_packet)
            self.assertEqual(self.version,"1")
            short = header+block(1)+block(5)+block(0)
            call("config",body=short)
            self.assertEqual(call("config"),short)
            self.assertEqual(self.version,"2")
            self.assertFalse(call("config",user="bob"))
            call("clip",400,packet,stamp="bad metadata")
            call("clip",body=packet,stamp="YWJj")
            # Another device replaces both records immediately after the first SELECT.
            connect = sqlite3.connect
            class Race(sqlite3.Connection):
                def execute(self, sql, args=()):
                    cursor = super().execute(sql,args)
                    if "FROM objects" not in sql or "clip" not in args:
                        return cursor
                    class Once:
                        def fetchone(self):
                            row = cursor.fetchone()
                            with closing(connect(sync.DB)) as writer, writer:
                                writer.execute("UPDATE objects SET rev=2 WHERE owner='alice' AND slot IN ('clip','clip_info')")
                                writer.execute("UPDATE objects SET data='ZGVm' WHERE owner='alice' AND slot='clip_info'")
                            return row
                    return Once()
            with replace_attr.object(sqlite3,"connect",lambda *a,**kw: connect(*a,factory=Race,**kw)):
                self.assertEqual(call("clip"),packet)
                self.assertEqual((self.version,self.stamp),("1","YWJj"))
            self.assertEqual(call("clip"),packet)
            self.assertEqual(self.stamp,"ZGVm")
            self.assertFalse(call("clip",user="bob"))
            self.assertFalse(call("clip",rev="2"))
            call("clip",409,packet,user="alice",rev="0")
            call("clip",body=packet)
            call("clip")
            self.assertIsNone(self.stamp)
            self.assertEqual(call("delta",user="bob",rev="0"),b"0\n")
            first=b"english\ttest\ttest\t1\t0\t0\t0\t0\t"+b"a"*32+b":1"
            second=b"pinyin\tni\t"+'你'.encode()+b"\t1\t0\t0\t0\t0\t"+b"b"*32+b":1"
            one=sync.snapshot([first])
            base=one.splitlines()[0].decode()
            call("words",body=one,user="bob",rev="0")
            self.assertEqual(call("delta",user="bob",rev=base),b"1\n")
            two=sync.snapshot([first,second])
            patch=two.splitlines()[0]+b"\n"+second+b"\n"
            call("delta",422,one.splitlines()[0]+b"\n"+second+b"\n",user="bob",rev="1")
            call("delta",422,patch+second+b"\n",user="bob",rev="1")
            call("delta",body=patch,user="bob",rev="1")
            call("delta",409,patch,user="bob",rev="1")
            call("delta",body=patch,user="bob",rev="2")
            self.assertEqual(self.version,"2")
            self.assertEqual(call("delta",user="bob",rev=base),b"1\n"+sync.snapshot([second]))
            self.assertEqual(call("delta",user="bob",rev="0"),b"0\n"+two)
            many = b"english\ta\tA\t65\t0\t0\t0\t0" + b"".join(
                b"\t%032x:1" % i for i in range(65))
            for bad in (two[:-1], b"broken", sync.snapshot([many]), sync.snapshot([first,b""]),
                        sync.snapshot([first,first]), sync.snapshot([]).rstrip()):
                call("words",422,bad,user="bob",rev="2")
            self.assertEqual(call("delta",user="bob",rev=base),b"1\n"+sync.snapshot([second]))
            self.assertEqual(call("words",user="bob"),two)
            self.assertEqual(self.version,"2")
            call("words",body=sync.snapshot([]),user="bob",rev="2")
            self.assertEqual(call("words"),b"one")


if __name__=="__main__":
    unittest.main()
