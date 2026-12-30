"""Manifest and source contracts, no Android execution."""
import copy
import json
import unittest
from pack import DOC,SOURCE,read_files,validate


class Interface(unittest.TestCase):
    def test_effects(self):
        for name in ("wave","rise"):
            d=validate(read_files(DOC/"examples"/name))
            self.assertEqual(name,d["effect"])
            for bad in [{"step":0},{"default":301},{"max":1000},{"visibleIf":"duration"}]:
                x=copy.deepcopy(d)
                x["controls"][2].update(bad)
                with self.assertRaises(ValueError):
                    validate({"pack.json":json.dumps(x).encode()})
        keyboard=(SOURCE/"FuxiKeyboard.kt").read_text()
        self.assertNotIn('flag("flight"',keyboard)
        self.assertNotIn('flag("glow"',keyboard)
        self.assertIn('selected("效果")?.motion',keyboard)
        self.assertIn('effects.emit(source,spec,glyph)',keyboard)
        self.assertNotIn('glyph',(SOURCE/"StudioArt.kt").read_text())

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

    def test_studio(self):
        files=read_files(DOC/"examples/terrace")
        validate(files)
        # Unpinned source is allowed only by the explicit Studio engine.
        files["tiles.html"]=files["tiles.html"].replace(b"18,",b"12,")
        doc=validate(files)
        del doc["keyHtml"]["engine"]
        with self.assertRaises(ValueError):
            validate({**files,"pack.json":json.dumps(doc).encode()})
        for malformed in [b"<script>1</script>",files["dunes.html"].replace(b"#18344B",b"url(file:///foo)"),
                          files["dunes.html"]+b"<script>42</script>"]:
            with self.assertRaises(ValueError):
                validate({**files,"dunes.html":malformed})
        art=(SOURCE/"StudioArt.kt").read_text()
        for token in ("JS_FEATURE_ISOLATE_TERMINATION","JS_FEATURE_ISOLATE_MAX_HEAP_SIZE",
                      "setMaxEvaluationReturnSizeBytes(32768)","get(2,TimeUnit.SECONDS)",
                      "List(4){ row.getInt(it) }","require(++count<=256)","isolate.close()","sandbox.close()"):
            self.assertIn(token,art)
        for token in ("android.webkit","addJavascriptInterface","java.net.","InputConnection","ClipboardManager"):
            self.assertNotIn(token,art)
        self.assertNotIn("StudioArt",(SOURCE/"FuxiKeyboard.kt").read_text())
        self.assertNotIn(".render(",(SOURCE/"LiquidScene.kt").read_text())

    def test_fixed_path(self):
        files=read_files(DOC/"examples/tide")
        doc=json.loads((DOC/"fixtures/theme.json").read_text())
        for path in ("/brand/dusk.json","//bad.json","/../bad.json","/x%2Fy.json",
                     "/logo.png","/dusk.json?q=x","https://localhost/file.json","/dusk.json\r\nx:1"):
            doc["background"]["assetPath"]=path
            candidate={**files,"pack.json":json.dumps(doc).encode()}
            if path=="/brand/dusk.json":
                validate(candidate)
            else:
                with self.assertRaises(ValueError):
                    validate(candidate)

    def test_legacy(self):
        for name in ["nine","aurora","jade","pages","lagoon"]:
            doc=validate(read_files(DOC/"examples"/name))
            self.assertNotIn("themes",doc)
        state=(SOURCE/"InterfaceState.kt").read_text()
        for fragment in ['owner(c)==null && ResourcePacks.slots.any','putString("undo"', 'remove("undo")',
                         'editor.putString(slot,pack?.takeIf','store(c).getString("preferred/"']:
            self.assertIn(fragment,state)
        self.assertIn("custom.json().toString()",state)
        self.assertIn('JSONObject(saved)',state)
        for forbidden in ["fx_visual_grants","keyboard_presets","key_layout","PackAccess"]:
            self.assertNotIn(forbidden,state)

    def test_navigation_and_export(self):
        control=(SOURCE.parents[1]/"ControlCenter.kt").read_text()
        for fragment in ["0 -> interfacePicker()","1 -> editInterface()","in 20..24 ->",
                         'tool(R.drawable.ic_clip_add,"导入主题")','tool(R.drawable.ic_clip_edit,"编辑 · "+title){open(1)}','InterfaceState.select(this@ControlCenter,pack)',
                         'InterfaceState.palette(this@ControlCenter,t)','InterfaceState.undo(this@ControlCenter)']:
            self.assertIn(fragment,control)
        self.assertEqual(control.count('pick("pack_in")'),1)
        self.assertIn('tool(R.drawable.ic_baseline_settings_24,"设置 · "+title){open(25)}',control)
        self.assertIn('26 -> studioPage()',control)
        self.assertNotIn('setTitle("AI 工作室 · "',control)
        self.assertIn('ThemeParts.wheel(context)',(SOURCE/'CompositionView.kt').read_text())
        self.assertEqual((SOURCE/'FuxiKeyboard.kt').read_text().count('!ThemeParts.wheel(ime)'),2)
        for slot in ("布局","极简26","极简九宫","数字页"):
            self.assertIn(f'picker(controls,"{slot}"',control)
        self.assertIn('item("添加布局与组件"',control)
        self.assertIn('card("旧版皮肤迁移")',control)
        self.assertIn('card("已安装的主题")',control)
        prefs=(SOURCE/"FuxiPrefs.kt").read_text()
        self.assertEqual(prefs.count("InterfaceState.overlay("),2)
        packs=(SOURCE/"ResourcePacks.kt").read_text()
        self.assertIn("InterfaceState.forget(c,dir)",packs)
        export=packs.split("fun export(")[1]
        self.assertIn('m.put("themes"',export)
        # Only the media sliders may leave the local permission store.
        self.assertEqual([line.strip() for line in export.splitlines()
                          if "PackAccess" in line or ("prefs" in line and "FuxiPrefs(c).let" not in line and "prefs.tone(" not in line)], [])
        self.assertIn('applyMediaValues(c,base.title,spec)',export)
        media=packs.split('fun applyMediaValues(')[1].split('fun applyPalette(')[0]
        self.assertEqual([line.strip() for line in media.splitlines()[1:] if line.strip()],[
            'val prefs=PackAccess.store(c)',
            'for(key in listOf("volume","opacity")){',
            'val path="$title/$key"',
            'if(prefs.contains(path))spec.put(key,prefs.getInt(path,0).coerceIn(0,100))',
            '}', '}'])
        self.assertIn('DefaultPages.normalize(src).getJSONObject(target)',export)
        self.assertIn('if(wheelConfigured(c))doc.put("wheel"',(SOURCE/'ThemeParts.kt').read_text())
        studio=(SOURCE/'ThemeStudio.kt').read_text()
        self.assertIn('applyMediaValues(context,pack.title,it)',studio)
        self.assertIn('applyPalette(data,theme)',studio)
        self.assertNotIn('rows.length()<16',studio)


if __name__=="__main__":
    unittest.main()
