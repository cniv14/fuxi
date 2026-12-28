"""Offline regression contracts and structured patch examples. Never contact a provider."""
import json
import unittest
from pack import SOURCE, DOC, read_files, validate

class Studio(unittest.TestCase):
    def test_model(self):
        files=read_files(DOC/"examples/terrace")
        def apply(patch):
            self.assertTrue(all(k in files and k.endswith((".json",".html",".css",".js")) for k in patch))
            result=validate({**files,**{k:v.encode() for k,v in patch.items()}})
            self.assertEqual(result["id"],"terrace")
            return result
        doc=json.loads(files["pack.json"])
        doc["keyHtml"]["ink"]="#607080"
        self.assertEqual(apply({"pack.json":json.dumps(doc)})["keyHtml"]["ink"],"#607080")
        for name in ("../pack.json","/pack.json","app.xml","new.js","keys.png"):
            with self.assertRaises(AssertionError): apply({name:"x"})
        with self.assertRaises(ValueError): apply({"tiles.html":"<script>bad()</script>"})
        self.assertNotEqual(json.loads(files["pack.json"])["keyHtml"]["ink"],"#607080")

    def test_boundaries(self):
        code=(SOURCE/"ThemeStudio.kt").read_text()
        for text in ("name in original && names.matches(name)",'old?.opt(field)==next?.opt(field)',
                     'ResourcePacks.read(root,true)','previous=current','StudioFrame(ResourcePacks.read(root,true))',
                     'changes.opt("skill")=="theme_preview"','original.getValue(name)'):
            self.assertIn(text,code)
        for text in ("MediaProjection","ClipboardManager","InputConnection","WindowManager","WebView",
                     "Runtime.getRuntime","SharedPreferences","java.net","evaluateJavaScript","AiProfiles"):
            self.assertNotIn(text,code)
        control=(SOURCE.parents[1]/"ControlCenter.kt").read_text()
        self.assertIn("if(include)preview.capture() else null",control)
        self.assertIn("image?.let(studio::screenshot)",control)
        view=(SOURCE/"StudioPreview.kt").read_text()
        for text in ["scene.begin(","wall.copy(document=null,access=null,studio=null)","effects.emit(marker","renderer.drawKey","onPause","scene.end()"]:
            self.assertIn(text,view)
        snap=view.split("fun capture():Bitmap")[1]
        for text in ["Bitmap.createBitmap(960,400","copy(icons=emptyMap())","paintKeys(canvas,960,400,safe,null,null)"]:
            self.assertIn(text,snap)
        for text in ["window","scene.","wallpaper","previewAtlas","InputConnection","PixelCopy"]:
            self.assertNotIn(text,snap)
        self.assertIn('capture.isChecked=false',control)
        self.assertIn('studio.patch(WritingTools',control)
        self.assertIn('perform(true) { studio.save();null }',control)

    def test_credentials(self):
        code=(SOURCE/"AiProfiles.kt").read_text()
        self.assertIn('url(slot)==address',code)
        self.assertIn('pair.getString(0)==address',code)
        self.assertIn('SyncCipher.crypt(vault',code)
        client=(SOURCE/"WritingTools.kt").read_text()
        self.assertIn('require(id==2)',client)
        self.assertIn('token("default",SpeechProtocol.addresses[2])',client)
        self.assertIn('credential("polish",target)',client)
        self.assertIn('token("default",address)',code)
        self.assertIn('disableLinkedCandidates(slot)',code)
        cloud=(SOURCE/"CloudService.kt").read_text()
        self.assertIn('token("default",url)',cloud)
        self.assertIn('CloudProtocol.request(model(p)',cloud)
        self.assertIn("instanceFollowRedirects=false",client)
        self.assertIn('flag("private",false)',client)
        design=client.split("fun design(")[1]
        for text in ("examples()","clipboard","style.isNotBlank","read(\"polish\")"):
            self.assertNotIn(text,design)
        self.assertNotIn("ai_profiles_local",(SOURCE/"ResourcePacks.kt").read_text())

if __name__=="__main__": unittest.main()
