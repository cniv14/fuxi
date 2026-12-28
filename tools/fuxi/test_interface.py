"""Manifest and source contracts, no Android execution."""
import copy
import json
import unittest
from pack import DOC,SOURCE,read_files,validate


class Interface(unittest.TestCase):
    def test_themes(self):
        original=validate(read_files(DOC/"examples/harbor"))
        self.assertEqual(len(original["pages"]),4)
        self.assertEqual(original["defaultTheme"],original["themes"][0]["name"])
        self.assertNotEqual(original["themes"][0]["day"],original["themes"][0]["night"])
        for mutation in [
            lambda d:d.update(defaultTheme="missing"),
            lambda d:d.update(api=1),
            lambda d:d["themes"].append(d["themes"][0]),
            lambda d:d["themes"][0]["night"].pop(),
            lambda d:d["themes"][0].update(name=""),
            lambda d:d["themes"][1]["day"].append("#222222"),
            lambda d:d["themes"][0]["day"].__setitem__(0,"red"),
        ]:
            doc=copy.deepcopy(original)
            mutation(doc)
            with self.assertRaises(ValueError):
                validate({"pack.json":json.dumps(doc).encode()})

    def test_legacy(self):
        for name in ["nine","aurora","jade","pages","lagoon"]:
            doc=validate(read_files(DOC/"examples"/name))
            self.assertNotIn("themes",doc)
        state=(SOURCE/"InterfaceState.kt").read_text()
        for fragment in ['owner(c)==null && ResourcePacks.slots.any','putString("undo"', 'remove("undo")',
                         'editor.putString(slot,pack?.takeIf','store(c).getString("preferred/"']:
            self.assertIn(fragment,state)
        for forbidden in ["fx_visual_grants","keyboard_presets","key_layout","PackAccess"]:
            self.assertNotIn(forbidden,state)

    def test_navigation_and_export(self):
        control=(SOURCE.parents[1]/"ControlCenter.kt").read_text()
        for fragment in ["0 -> interfacePicker()","1 -> editInterface()","in 20..24 ->",
                         'button("导入界面包")','button("编辑界面",true)','InterfaceState.select(this@ControlCenter,pack)',
                         'InterfaceState.palette(this,options.getOrNull','InterfaceState.undo(this@ControlCenter)']:
            self.assertIn(fragment,control)
        self.assertEqual(control.count('pick("pack_in")'),1)
        prefs=(SOURCE/"FuxiPrefs.kt").read_text()
        self.assertEqual(prefs.count("InterfaceState.overlay("),2)
        packs=(SOURCE/"ResourcePacks.kt").read_text()
        self.assertIn("InterfaceState.forget(c,dir)",packs)
        export=packs.split("fun export(")[1]
        self.assertIn('m.put("themes"',export)
        self.assertNotIn("PackAccess.store",export)


if __name__=="__main__":
    unittest.main()
