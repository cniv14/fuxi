"""Portable subset returned from a Beijihu editor, without Android or disk archives."""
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

    def test_export_paths(self):
        root = Path(__file__).resolve().parents[2]/"app/src/main/java/cn/fuxi"
        export = (root/"input/fuxi/ResourcePacks.kt").read_text().split("fun export(")[1]
        self.assertIn("portable=true",(root/"ControlCenter.kt").read_text())
        for fragment in ["if(portable)continue","if(!portable)",'src.remove("feedback")',
                         "fx?.takeIf { it.controls.isNotEmpty() }","image.length()<=160*1024"]:
            self.assertIn(fragment,export)


if __name__=="__main__":
    unittest.main()
