import base64
import io
import tempfile
import unittest
import sync


class SyncTest(unittest.TestCase):
    def test_round_trip(self):
        with tempfile.TemporaryDirectory() as temp:
            sync.DB = temp + "/db"
            for name in ("alice","bob"):
                sync.account(name,b"test-password")
            def call(slot, status=200, body=None, user="alice", rev=None):
                env = dict(PATH_INFO="/v1/"+slot, REQUEST_METHOD="GET" if body is None else "PUT",
                           HTTP_AUTHORIZATION="Basic "+base64.b64encode((user+":test-password").encode()).decode(),
                           CONTENT_LENGTH=str(len(body or b"")), HTTP_X_REVISION=rev)
                env["wsgi.input"] = io.BytesIO(body or b"")
                def check(code, headers):
                    self.assertEqual(int(code[:3]), status)
                    self.version = dict(headers)["X-Revision"]
                return b"".join(sync.application(env,check))
            call("account",401,user="unknown")
            call("account")
            call("words",body=b"one",rev="0")
            call("words",409,b"stale",rev="0")
            self.assertEqual(call("words"),b"one")
            self.assertEqual(self.version,"1")
            self.assertFalse(call("words",user="bob"))
            call("scheme",400,b"broken")
            call("scheme",body=b"PK\x03\x04zip")
            self.assertEqual(call("scheme"),b"PK\x03\x04zip")
            call("clip",413,b"short")
            packet=bytes.fromhex("00"*12+"cea7403d4d606b6e074ec5d3baf39d18d0d1c8a799996bf0265b98b5d48ab919")
            call("clip",body=packet)
            self.assertEqual(call("clip"),packet)
            self.assertFalse(call("clip",user="bob"))


if __name__=="__main__":
    unittest.main()
