"""Portable subset returned from a Beijihu editor, without Android or disk archives."""
import hashlib
import json
import unittest
from pathlib import Path
import pack


class Portable(unittest.TestCase):
    def test_reimport(self):
        m = json.loads((pack.DOC/"examples/polar-bay/pack.json").read_text())
        m["id"] = "polar-a189de148abc"
        m["defaultTheme"] = "杏茶"
        for o in m["controls"]:
            if o["id"] == "duration":
                o["default"] = 525
        self.assertEqual(pack.validate({"pack.json":json.dumps(m).encode()}),m)
        m["feedback"] = True
        with self.assertRaises(ValueError):
            pack.validate({"pack.json":json.dumps(m).encode()})

    def test_mist(self):
        files=pack.read_files(pack.DOC/"examples/mist")
        spec=pack.validate(files)["media"]
        java=(pack.SOURCE/"ThemeMedia.java").read_text()
        for name in ("base","surface","overlay"):
            self.assertIn(hashlib.sha256(files[spec[name]]).hexdigest(),java)
        self.assertIn("setJavaScriptEnabled(false)",java)
        self.assertNotIn("addJavascriptInterface",java)
        for key in ("tap","stamp"):
            with self.assertRaises(ValueError):
                pack.validate(dict(files,**{spec[key]:b"bad"}))
        # Unreviewed HTML may travel, but the Android role digest gate denies rendering.
        files[spec["surface"]]=b"<script>throw Error()</script>"
        self.assertEqual(pack.validate(files)["media"],spec)
        self.assertNotIn(hashlib.sha256(files[spec["surface"]]).hexdigest(),java)
        self.assertIn("mask&approved",java)
        self.assertIn("media.files.getValue(original)",(pack.SOURCE/"ResourcePacks.kt").read_text())

    def test_export_paths(self):
        root = Path(__file__).resolve().parents[2]/"app/src/main/java/cn/fuxi"
        export = (root/"input/fuxi/ResourcePacks.kt").read_text().split("fun export(")[1]
        self.assertIn("portable=true",(root/"ControlCenter.kt").read_text())
        for fragment in ["if(portable)continue","if(!portable)",'src.remove("feedback")',
                         "filter { it.controls.isNotEmpty() }","image.length()<=160*1024"]:
            self.assertIn(fragment,export)


if __name__=="__main__":
    unittest.main()
