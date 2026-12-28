"""Model checks against the literal Kotlin import patterns, no YAML execution."""
import re
import unittest
from pack import DOC,SOURCE

class Import(unittest.TestCase):
    def test_literals(self):
        code=(SOURCE/"ThemeImport.kt").read_text()
        color,tap=[re.compile(x) for x in re.findall('Regex\\("""(.*?)"""\\)',code)]
        values=[m[2][-6:] for line in (DOC/"fixtures/sample.trime.yaml").read_text().splitlines()
                if (m:=color.fullmatch(line.strip()))]
        self.assertEqual(values,["FFFFFF","123456","EEF2EE","008877","112233","FAFAFA"])
        self.assertIsNone(color.fullmatch("back_color: !include foo"))
        self.assertIsNone(color.fullmatch("back_color: 0xeeeeee; extra"))
        self.assertEqual(tap.match("- {click: 'q', long_click: 1}")[1],"q")
        self.assertIsNone(tap.match("- {click: Escape}"))
        self.assertNotIn("WebView",code)
    def test_install(self):
        code=(SOURCE/"ResourcePacks.kt").read_text()
        install=code.split("fun install(")[1].split("fun parse(")[0]
        self.assertLess(install.index("ThemeImport.convert"),install.index("val pack=read(stage,true)"))
        self.assertIn("original(c,dir.name).delete()",code)
        self.assertNotIn("original(c,",code.split("fun export(")[1])

if __name__=="__main__": unittest.main()
