"""Source/data contract checks. Requires jsonschema. No Android or on-disk archive."""
import hashlib
import io
import json
import re
import unittest
import zipfile
from pathlib import Path

from jsonschema import Draft202012Validator

ROOT = Path(__file__).resolve().parents[2]
DOC = ROOT / "docs/packs"
SRC = ROOT / "app/src/main/java/cn/fuxi/input/fuxi"
KOTLIN = (SRC / "ResourcePacks.kt").read_text()
SCHEMA = json.loads((DOC / "pack.schema.json").read_text())
VALIDATOR = Draft202012Validator(SCHEMA)
V2 = Draft202012Validator(json.loads((DOC / "pack2.schema.json").read_text()))


def literal(name):
    raw = re.search(r'val ' + name + r'=Regex\("""(.*?)"""\)', KOTLIN)
    if raw:
        return re.compile(raw[1])
    return re.compile(json.loads(re.search(r'val ' + name + r'=Regex\((".+?")\)', KOTLIN)[1]))


def archive(entries):
    out = io.BytesIO()
    with zipfile.ZipFile(out, "w") as z:
        for name, data in entries:
            z.writestr(name, data)
    return out.getvalue()


class PackContracts(unittest.TestCase):
    def test_samples(self):
        Draft202012Validator.check_schema(SCHEMA)
        samples = sorted((DOC / "examples").glob("*/pack.json"))
        self.assertGreaterEqual(len(samples), 4)
        for manifest in samples:
            with self.subTest(example=manifest.parent.name):
                doc = json.loads(manifest.read_text())
                (V2 if doc["api"]==2 else VALIDATOR).validate(doc)
                self.assertTrue(literal("slot").fullmatch(f"{doc['id']}-{doc['version']}"))
                files = {p.name: p.read_bytes() for p in manifest.parent.iterdir()}
                bg = doc.get("background", {})
                refs = {bg[k] for k in ("src", "html", "css", "js") if k in bg}
                if "keyHtml" in doc:
                    refs.add(doc["keyHtml"]["src"])
                if "feedback" in bg:
                    refs.add(bg["feedback"]["js"])
                for component in ("keys","pattern"):
                    refs.update(doc.get(component, {}).get("icons", {}).values())
                refs.update(v for k,v in doc.get("media",{}).items() if k in {"base","surface","overlay","stamp","tap"})
                self.assertEqual(set(files), refs | {"pack.json"})
                self.assertTrue(all(literal("path").fullmatch(n) for n in files))
                with zipfile.ZipFile(io.BytesIO(archive(files.items()))) as z:
                    self.assertIsNone(z.testzip())
                if bg.get("type") == "canvas":
                    self.assertEqual(files[bg["html"]].decode().strip(), '<canvas id="fx"></canvas>')
                    self.assertTrue(literal("palette").fullmatch(files[bg["css"]].decode().strip()))
                script = bg.get("feedback", bg).get("js")
                if script:
                    matches = [literal("rule").fullmatch(s) for s in files[script].decode().splitlines()]
                    events = [match[1] for match in matches]
                    for match in matches:
                        self.assertTrue(120 <= int(match[3] or 650) <= 3000)
                        self.assertTrue(5 <= int(match[4] or 55) <= 100)
                    self.assertEqual(len(set(events)), len(events))
                rows = doc.get("layout", {}).get("rows")
                if rows:
                    taps = {k if isinstance(k,str) else k["tap"] for row in rows for k in row["keys"]}
                    self.assertTrue({"⌫"," ","↵","123"} <= taps)

    def test_rejected(self):
        for name in ["../x.png", "/x.png", "a\\x.js", "x.png.exe", "file:x.mp4", "a/b.css", ".js"]:
            self.assertIsNone(literal("path").fullmatch(name))
        for code in ['fetch("x")', 'fx.on("press","ring");alert(1)', 'fx.on("key","ring");',
                     'fx.on("press","clipboard");', 'fx.on("press",function(){});']:
            self.assertIsNone(literal("rule").fullmatch(code))
        base = {"api":1,"version":1,"id":"demo","layout":{"preset":"nine"}}
        for change in [{"api":2},{"version":0},{"id":"../x"},{"layout":{"preset":"unknown"}},
                       {"layout":{"rows":[{"keys":["Paste"]}]}},{"layout":{"rows":[{"keys":["a"]*15}]}},
                       {"background":{"type":"video","src":"https://test/v.mp4"}}]:
            self.assertFalse(VALIDATOR.is_valid({**base, **change}))
        blob = archive([("pack.json", b"sample")]).replace(b"sample", b"tamper")
        with zipfile.ZipFile(io.BytesIO(blob)) as z:
            self.assertEqual(z.testzip(), "pack.json")

    def test_reviewed_html(self):
        wall = (SRC / "ReviewedWall.kt").read_text()
        html = (DOC / "examples/tide/tide.html").read_bytes()
        self.assertIn(hashlib.sha256(html).hexdigest(), wall)
        self.assertNotIn(hashlib.sha256(html+b" ").hexdigest(), wall)
        for fragment in ("default-src 'none'", "connect-src 'none'", "worker-src 'none'", "base-uri 'none'"):
            self.assertIn(fragment, html.decode())
        for flag in ("blockNetworkLoads=true","allowFileAccess=false","allowContentAccess=false",
                     "domStorageEnabled=false","shouldInterceptRequest","shouldOverrideUrlLoading",
                     "request.deny()", 'access.allows(host.context,"interaction")', "hash in approved",
                     "onRenderProcessGone", "old.destroy()", "dispatchTouchEvent(event:MotionEvent)=false"):
            self.assertIn(flag, wall)
        for forbidden in ("addJavascriptInterface","loadUrl(","loadDataWithBaseURL","ClipboardManager",
                          "EditorInfo","InputConnection","KeyEvent","event.x","event.y"):
            self.assertNotIn(forbidden, wall)
        self.assertIn("require(api==2)", KOTLIN)
        self.assertIn("ReviewedWall.document(asset", KOTLIN)

    def test_api2(self):
        Draft202012Validator.check_schema(V2.schema)
        demo=json.loads((DOC/"examples/pages/pack.json").read_text())
        for target,preset in [("minimal26","nine"), ("minimal9","qwerty"), ("numbers","nine"), ("other","nine")]:
            self.assertFalse(V2.is_valid({**demo,"pages":{target:{"preset":preset}}}))
        self.assertFalse(V2.is_valid({**demo,"layout":{"preset":"nine"}}))
        self.assertFalse(VALIDATOR.is_valid({**demo,"api":1}))
        export=KOTLIN.split("fun export(")[1].split("private fun validateMedia")[0]
        self.assertLess(export.index("read(stage,true)"), export.index("openOutputStream"))
        for key in ("keyboard_presets","key_layout","filesDir"):
            self.assertNotIn(key,export)

    def test_patterns(self):
        painter=(SRC/"FuxiKeyView.kt").read_text()
        board=(SRC/"FuxiKeyboard.kt").read_text()
        self.assertIn('selected("图案")?.pattern', board)
        for needle in ("styles[key.main]", "pattern ?: palette?.pattern", "pressedMarks[key.main]",
                       "it.pressedInk", "style.icons[key.main]"):
            self.assertIn(needle, painter)
        for needle in ('"图案" to "pattern"', 'targets.values+components.keys', 'for((part,key) in components)',
                       'if(key!="background")', 'val pack=chosen(part) ?: continue'):
            self.assertIn(needle,KOTLIN)
        self.assertLess(KOTLIN.index("val expected=checkDirectory(zip)"),KOTLIN.index("ZipFile(zip).use"))

    def test_wiring(self):
        install=KOTLIN.split("fun install(")[1].split("fun parse(")[0]
        self.assertLess(install.index("crc==e.crc"), install.index("read(stage,true)"))
        self.assertLess(install.index("read(stage,true)"), install.index("stage.renameTo(dest)"))
        for fragment in ("!target.exists()", "size<=limit", "used==dir.list()", "isFinite()", "depth<=(if(foxy)24 else 8)"):
            self.assertIn(fragment, KOTLIN)
        surface = (SRC / "PackCanvas.kt").read_text()
        for forbidden in ("WebView", "evaluateJavascript", "addJavascriptInterface", "java.net", "ClipboardManager", "InputConnection"):
            self.assertNotIn(forbidden, surface + KOTLIN)
        keyboard = (SRC / "FuxiKeyboard.kt").read_text()
        for fragment in ('applyPackPages(nine)','active(ime,"数字页")','selected("键帽")','if(privateField) null','scene.composition(composing)'):
            self.assertIn(fragment, keyboard)
        control = (SRC.parents[1] / "ControlCenter.kt").read_text()
        for fragment in ('pick("pack_in")','ResourcePacks.install(this,uri)','previewResource(pack)','ResourcePacks.choose','ResourcePacks.remove'):
            self.assertIn(fragment, control)


if __name__ == "__main__":
    unittest.main()
