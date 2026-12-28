"""Offline format model and source wiring checks. No DNS or external requests."""
import json
import re
import unittest
from pack import DOC, SOURCE, read_files, validate


def palette(response):
    head,body=response.split("\r\n\r\n",1)
    lines=head.split("\r\n")
    if len(head)+4>8192 or not re.fullmatch(r"HTTP/1\.[01] 200( .*)?",lines[0]):
        raise ValueError()
    fields={}
    for line in lines[1:]:
        name,value=line.split(":",1)
        name=name.lower()
        if name in fields or name in ("set-cookie","location","transfer-encoding","content-encoding"):
            raise ValueError()
        fields[name]=value.strip()
    if fields.get("content-type","").lower() not in ("text/plain","text/plain; charset=utf-8"):
        raise ValueError()
    if fields.get("content-length")!="7" or not re.fullmatch("#[a-fA-F0-9]{6}",body):
        raise ValueError()
    return body


class Visual(unittest.TestCase):
    def test_host(self):
        files=read_files(DOC/"examples/tide")
        files["pack.json"]=(DOC/"fixtures/palette.json").read_bytes()
        doc=validate(files)
        for host in ["127.0.0.1","localhost","x.local","x.internal","a.b:443","evil.test/","a@b.com",
                     "[::1]","xn--evil.com","a.com?x","a.com\r\nCookie: x","192.168.0.1"]:
            doc["background"]["paletteHost"]=host
            with self.assertRaises(ValueError):
                validate({**files,"pack.json":json.dumps(doc).encode()})

    def test_response(self):
        ok=json.loads((DOC/"fixtures/response.json").read_text())
        self.assertEqual(palette(ok),"#FFBB55")
        for bad in [ok.replace("200","302"),ok.replace("text/plain","text/html"),ok.replace(": 7",": 98765"),
                    ok.replace("FF","XX"),ok[:-1]]:
            with self.assertRaises(ValueError):
                palette(bad)
        for header in ["Set-Cookie: a=b","Transfer-Encoding: chunked","Content-Length: 7","Location: https://localhost"]:
            with self.assertRaises(ValueError):
                palette(ok.replace("Content-Type:",header+"\r\nContent-Type:"))

    def test_key_template(self):
        jade=read_files(DOC/"examples/jade")
        tide=read_files(DOC/"examples/tide")
        validate(jade)
        for files in [{**jade,"jade.html":tide["tide.html"]},{**tide,"tide.html":jade["jade.html"]},
                      {**jade,"jade.html":jade["jade.html"]+b" "}]:
            with self.assertRaises(ValueError):
                validate(files)
        code=(SOURCE/"FuxiKeyView.kt").read_text()
        self.assertEqual(code.count("htmlFace(canvas,"),2)
        self.assertNotIn("WebView",code)
        self.assertIn("if(privateField || prefs.flag",(SOURCE/"FuxiKeyboard.kt").read_text())
        access=(SOURCE/"PackAccess.kt").read_text()
        self.assertIn("opts.outWidth!=(if(panel)960 else 192)",access)
        self.assertIn('edit.remove(key("atlas"))',access)

    def test_panel(self):
        files=read_files(DOC/"examples/lagoon")
        doc=validate(files)
        doc["keyHtml"].pop("panel")
        with self.assertRaises(ValueError):
            validate({**files,"pack.json":json.dumps(doc).encode()})
        geometry=(SOURCE/"PanelGeometry.kt").read_text()
        for forbidden in ("caption","action(","inputConnection","EditorInfo","prefs.","MotionEvent"):
            self.assertNotIn(forbidden,geometry.replace("custom captions",""))
        for expected in ("page.slots(960,400)","singleOrNull()","JSONArray()"):
            self.assertIn(expected,geometry)
        painter=(SOURCE/"FuxiKeyView.kt").read_text()
        self.assertIn("panelTarget==target && it.geometry==PanelGeometry.encode(page)",painter)
        self.assertIn("grid.background=",(SOURCE/"FuxiKeyboard.kt").read_text())

    def test_permissions(self):
        network=(SOURCE/"PackPalette.kt").read_text()
        web=(SOURCE/"ReviewedWall.kt").read_text()
        control=(SOURCE.parents[1]/"ControlCenter.kt").read_text()
        self.assertIn("PackPalette.fetch(this@ControlCenter,access)",control)
        for expected in ["addresses.all(::publicAddress)","InetSocketAddress(addresses.first(),443)",
                         'endpointIdentificationAlgorithm="HTTPS"',"GET $PATH","Proxy.NO_PROXY","tls.startHandshake()",
                         "a==169 && b==254","a==172 && b in 16..31","a==192","a==100 && b in 64..127"]:
            self.assertIn(expected,network)
        self.assertNotIn("PackPalette.fetch",web)
        self.assertNotIn("reviewedHtml",web)
        self.assertIn('!access.allows(host.context,"interaction")',web)
        self.assertIn("blockNetworkLoads=true",web)
        self.assertIn("PackAccess.clear(c,pack.title)",(SOURCE/"ResourcePacks.kt").read_text())


if __name__=="__main__":
    unittest.main()
