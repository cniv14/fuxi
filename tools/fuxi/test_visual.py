"""Offline format model and source wiring checks. No DNS or external requests."""
import json
import struct
import zlib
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

    def test_remote_kinds(self):
        files=read_files(DOC/"examples/tide")
        for kind in ("image","theme"):
            doc=json.loads((DOC/f"fixtures/{kind}.json").read_text())
            validate({**files,"pack.json":json.dumps(doc).encode()})
            doc["background"].pop("paletteHost")
            with self.assertRaises(ValueError):
                validate({**files,"pack.json":json.dumps(doc).encode()})
        doc["background"].update(paletteHost="assets.example.invalid",assetKind="script")
        with self.assertRaises(ValueError):
            validate({**files,"pack.json":json.dumps(doc).encode()})
        code=(SOURCE/"RemoteVisual.kt").read_text()
        for fragment in ('"image/png",131072','"application/json",1024','input.int in 1..512',
                         'crc.value.toInt()', 'name !in result', 'result.size==4', 'n in 5..45'):
            self.assertIn(fragment,code)
        access=(SOURCE/"PackAccess.kt").read_text()
        for flag in ("run","network"):
            self.assertTrue(any(f'!on && flag=="{flag}"' in line and 'remove(key("asset"))' in line
                                for line in access.splitlines()))
        self.assertNotIn("saveAsset",(SOURCE/"ResourcePacks.kt").read_text())

    def test_theme_fixture(self):
        def accepted(obj):
            return (set(obj)=={"start","end","axis","opacity"} and
                    all(re.fullmatch(r"#[a-fA-F0-9]{6}",obj[k]) for k in ("start","end")) and
                    obj["axis"] in ("vertical","horizontal","diagonal") and
                    type(obj["opacity"]) is int and 5<=obj["opacity"]<=45)
        theme=json.loads((DOC/"fixtures/theme-response.json").read_text())
        self.assertTrue(accepted(theme))
        for change in ({"start":"red"},{"url":"https://localhost"},{"opacity":46},{"opacity":0.5},{"axis":"script"}):
            self.assertFalse(accepted({**theme,**change}))

    def test_png_structure(self):
        # Synthetic chunk framing only, not Android image decoding.
        def chunk(tag,data):
            return struct.pack(">I",len(data))+tag+data+struct.pack(">I",zlib.crc32(tag+data))
        def png(w=1,extra=b""):
            return (b"\x89PNG\r\n\x1a\n"+chunk(b"IHDR",struct.pack(">IIBBBBB",w,1,8,2,0,0,0))+
                    extra+chunk(b"IDAT",zlib.compress(b"\0\0\0\0"))+chunk(b"IEND",b""))
        def accepted(data):
            if not data.startswith(b"\x89PNG\r\n\x1a\n") or len(data)>131072:
                return False
            pos,payload=8,0
            for i in range(64):
                if pos+12>len(data):
                    return False
                size,tag=struct.unpack_from(">I4s",data,pos)
                end=pos+8+size
                if end+4>len(data) or zlib.crc32(data[pos+4:end])!=struct.unpack_from(">I",data,end)[0]:
                    return False
                if i==0:
                    if tag!=b"IHDR" or size!=13:
                        return False
                    w,h,bits,kind,compression,filtering,lace=struct.unpack_from(">IIBBBBB",data,pos+8)
                    if not (1<=w<=512 and 1<=h<=512 and bits==8 and kind in (2,6) and not (compression or filtering or lace)):
                        return False
                elif tag==b"IDAT":
                    payload+=size
                elif tag==b"IEND":
                    return payload>0 and size==0 and end+4==len(data)
                else:
                    return False
                pos=end+4
            return False
        self.assertTrue(accepted(png()))
        for bad in (png(513),png(0),png()[:-1],png()+b"x",png().replace(b"IDAT",b"xDAT"),
                    png(extra=chunk(b"acTL",b"x")),png()+bytes(131072)):
            self.assertFalse(accepted(bad))

    def test_refresh_bound_to_click(self):
        access=(SOURCE/"PackAccess.kt").read_text()
        broker=(SOURCE/"PackPalette.kt").read_text()
        control=(SOURCE.parents[1]/"ControlCenter.kt").read_text()
        click=control.split('box.button("立即获取"+remote.title)',1)[1].split("private fun generateKeyAtlas",1)[0]
        self.assertLess(click.index("access.networkGrant("), click.index("work("))
        self.assertIn("access.saveAsset(this@ControlCenter,grant,data)",click)
        self.assertIn('putString(key("networkGrant"),java.util.UUID.randomUUID()',access)
        self.assertIn('remove(key("networkGrant"))',access)
        self.assertIn('check(networkGrant(c)==grant)',access)
        self.assertIn("access.networkGrant(c)==grant",broker)
        self.assertIn("remaining>0 && authorized()",broker)
        self.assertIn("if(access.affectsOverlay(changed))", (SOURCE/"ReviewedWall.kt").read_text())

    def test_hidden_scene(self):
        scene=(SOURCE/"LiquidScene.kt").read_text()
        web=(SOURCE/"ReviewedWall.kt").read_text()
        self.assertIn("override fun onVisibilityChanged(",scene)
        self.assertIn("updatePlayback(windowVisibility==VISIBLE && isShown)",scene)
        self.assertIn("if(windowVisibility==VISIBLE && isShown)it.start()",scene)
        self.assertIn("visible(host.windowVisibility==View.VISIBLE && host.isShown)",web)
        self.assertIn("visibilitySent && active==show",web)

    def test_permissions(self):
        network=(SOURCE/"PackPalette.kt").read_text()
        web=(SOURCE/"ReviewedWall.kt").read_text()
        control=(SOURCE.parents[1]/"ControlCenter.kt").read_text()
        self.assertIn("PackPalette.fetch(this@ControlCenter,access,grant)",control)
        for expected in ["addresses.all(::publicAddress)","InetSocketAddress(addresses.first(),443)",
                         'endpointIdentificationAlgorithm="HTTPS"',"GET ${access.resourcePath}","Proxy.NO_PROXY","tls.startHandshake()",
                         "a==169 && b==254","a==172 && b in 16..31","a==192","a==100 && b in 64..127"]:
            self.assertIn(expected,network)
        self.assertNotIn("PackPalette.fetch",web)
        self.assertNotIn("reviewedHtml",web)
        self.assertIn('access.allows(host.context,"interaction") && !access.allows(host.context,"network")',web)
        self.assertIn('!interactionAllowed())return',web)
        self.assertIn('presses.accept(down,SystemClock.uptimeMillis())',web)
        self.assertIn('SDK_INT<30 && !enabled',control)
        self.assertIn('SDK_INT>=30 && pack.document',(SOURCE/"LiquidScene.kt").read_text())
        self.assertIn("blockNetworkLoads=true",web)
        self.assertIn("PackAccess.clear(c,pack.title)",(SOURCE/"ResourcePacks.kt").read_text())


if __name__=="__main__":
    unittest.main()
