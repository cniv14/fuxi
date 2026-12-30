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
                     'ResourcePacks.read(root,true)','history.patch(next','StudioFrame(ResourcePacks.read(root,true))',
                     'changes.opt("skill")=="theme_preview"','original.getValue(name)'):
            self.assertIn(text,code)
        for text in ("MediaProjection","ClipboardManager","InputConnection","WindowManager","WebView",
                     "Runtime.getRuntime","SharedPreferences","java.net","evaluateJavaScript","AiProfiles"):
            self.assertNotIn(text,code)
        control=(SOURCE.parents[1]/"ControlCenter.kt").read_text()
        self.assertIn("if(include)preview.capture(rich) else null",control)
        self.assertIn("image?.let(studio::screenshot)",control)
        view=(SOURCE/"StudioPreview.kt").read_text()
        for text in ["scene.begin(","wall.copy(document=null,access=null,studio=null)","effects.emit(marker","renderer.drawKey","onPause","scene.end()"]:
            self.assertIn(text,view)
        snap=view.split("fun capture(full:Boolean):Bitmap")[1]
        for text in ["Bitmap.createBitmap(960,400","copy(icons=emptyMap())","paintKeys(canvas,width,height,safe,null,null)"]:
            self.assertIn(text,snap)
        for text in ["window","scene.draw(","wallpaper","previewAtlas","InputConnection","PixelCopy","pressed","dispatchDraw","MediaProjection"]:
            self.assertNotIn(text,snap)
        self.assertLess(snap.index("return bitmap"),snap.index("scene.paintDraft"))
        for item in ("draft.wall?.let","paintKeys(canvas,width,height,painter,panel,null)","effects.sample(","requireNotNull(localWall)"):
            self.assertIn(item,snap)
        self.assertIn("file.canonicalFile.parentFile==pack.dir.canonicalFile",view)
        scene=(SOURCE/"LiquidScene.kt").read_text()
        local=scene.split("fun paintDraft(")[1].split("fun end()")[0]
        for item in ("wall===draftWall","offline==null","liveView==null","prepared && surface.isAvailable",
                     "surface.getBitmap(960,400)","media.draw(canvas)","canvasFx?.sample(canvas)"):
            self.assertIn(item,local)
        self.assertIn("pack.access==null && pack.document==null && pack.studio==null",scene)
        self.assertIn('capture.isChecked=false',control)
        self.assertIn('studio.patch(WritingTools',control)
        self.assertIn('perform(true) { studio.save();null }',control)

    def test_review_loop(self):
        control=(SOURCE.parents[1]/"ControlCenter.kt").read_text()
        body=control.split("fun reviewRequest(")[1].split('box.button("发送开发要求"')[0]
        for item in ("val rich=include && full.isChecked","setImageBitmap(image)","snapshot!==frame",
                     "target!=profiles.url(profiles.studio)","model!=profiles.model(profiles.studio)",
                     "files.toString()!=studio.files.toString()","if(!include && review.isChecked)",
                     "offerPreview={reviewRequest(request,files,true,true)}"):
            self.assertIn(item,body)
        order=[body.index(item) for item in ("preview.capture(rich)","setImageBitmap(image)",
               'setPositiveButton("确认发送")',"image?.let(studio::screenshot)",".design(target,model")]
        self.assertEqual(sorted(order),order)
        self.assertEqual(body.count("preview.capture("),1)
        self.assertEqual(body.count(".design("),1)
        design=(SOURCE/"WritingTools.kt").read_text().split("fun design(")[1]
        self.assertIn("require(!reply || png!=null)",design)
        self.assertIn('put("theme_preview",scope)',design)
        self.assertIn("data:image/png;base64,",design)
        self.assertEqual(design.count("post(target,key,"),1)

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
