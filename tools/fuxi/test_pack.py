"""Standard-library fixtures for the creator CLI. Only writes to temporary directories."""
import json
from pathlib import Path
import struct
import subprocess
import sys
import tempfile
import unittest
import warnings
import zipfile

from pack import DOC, pack, read_files, validate


class Creator(unittest.TestCase):
    def setUp(self):
        directory=tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.tmp=Path(directory.name)

    def test_reference_current(self):
        from pack_fields import appendix
        self.assertTrue((DOC/"HANDBOOK.md").read_text(encoding="utf-8").endswith(appendix()))

    def test_templates(self):
        cli=[sys.executable,"-B",str(Path(__file__).with_name("pack.py"))]
        for name in ("starter","showcase"):
            src=DOC/"templates"/(name+".zip")
            dest=self.tmp/name
            out=self.tmp/(name+".zip")
            subprocess.run(cli+["unpack",src,dest],check=True)
            self.assertNotEqual(subprocess.run(cli+["unpack",src,dest],capture_output=True).returncode,0)
            self.assertEqual(read_files(dest),read_files(DOC/"templates"/name))
            subprocess.run(cli+["pack",dest,out],check=True)
            self.assertEqual(src.read_bytes(),out.read_bytes())
        self.assertIs(validate(read_files(dest))["appearance"]["key_border"],False)

    def test_bundled_defaults(self):
        assets=DOC.parents[1]/"app/src/main/assets"
        base=validate(read_files(assets/"defaultpack"))
        old=(assets/"themes/palettes.txt").read_text(encoding="utf-8").splitlines()
        classic,simple=base["themes"]
        self.assertEqual(classic["name"],base["defaultTheme"])
        self.assertEqual(simple["name"],"极简")
        for key,i in [("day",0),("night",7)]:
            self.assertEqual(classic[key],["#"+c for c in old[i].split()[1:]])
        self.assertEqual(simple["day"][:8],"#e5e8ed #ffffff #22272e #ccd2db #2165b6 #acbbcf #b4bac2 #596372".split())
        self.assertEqual(simple["night"][:8],"#16191f #30353e #f2f5fa #242931 #98c8ff #465873 #0c0e12 #b7c1cf".split())
        self.assertEqual(set(base),{"api","id","version","themes","defaultTheme","feedback","appearance","wheel","pages"})
        self.assertFalse({"glass_wheel","wheel_bg","wheel_fg","wheel_highlight"} & base["wheel"].keys())
        self.assertEqual(base["appearance"]["height"],236)
        self.assertEqual(base["wheel"]["wheel_scale"],100)
        quiet=validate({"pack.json":(DOC/"templates/quiet.json").read_bytes()})
        self.assertIs(quiet["appearance"]["key_border"],False)
        self.assertEqual(quiet["appearance"]["gradient"],0)
        self.assertEqual(quiet["wheel"]["word_wheel"],"")
        self.assertEqual(quiet["feedback"]["motions"],[])

    def test_feedback(self):
        files=read_files(DOC.parents[1]/"app/src/main/assets/defaultpack")
        doc=validate(files)
        tap=doc["feedback"]["taps"][0]
        for fb in ({"version":2,"taps":[]},{"version":1,"taps":[tap,tap]},
                   {"version":1,"taps":[dict(tap,ms=41)]},{"version":1,"network":True},
                   {"version":1,"motions":False},{"version":1,"src":"pack.json"}):
            with self.assertRaises(ValueError):
                validate({"pack.json":json.dumps(dict(doc,feedback=fb)).encode()})
        doc["feedback"]={"version":1,"taps":[]}
        self.assertEqual(validate({"pack.json":json.dumps(doc).encode()}),doc)

    def test_handbook_mixed_pages(self):
        example=(DOC/"HANDBOOK.md").read_text(encoding="utf-8").split("## 组合与回读检查")[1].split("```json")[1].split("```")[0]
        doc=validate({"pack.json":example.encode()})
        doc["pages"]["full"]=doc.pop("layout")
        files={"pack.json":json.dumps(doc).encode()}
        out=self.tmp/"mixed.zip"
        pack(files,out)
        result=validate(read_files(out))
        self.assertEqual({key:v["preset"] for key,v in result["pages"].items()},
                         {"full":"nine","minimal26":"qwerty","numbers":"numbers"})
        self.assertEqual(result["wheel"]["wheel_scale"],105)

    def test_v1_content_under_api2(self):
        for example in (DOC/"examples").iterdir():
            files=read_files(example)
            doc=validate(files)
            if doc["api"]!=1:continue
            doc["api"]=2
            files["pack.json"]=json.dumps(doc).encode()
            self.assertEqual(validate(files),doc)
        doc={"api":2,"id":"dual","version":1,"layout":{"preset":"nine"},"pages":{"full":{"preset":"qwerty"}}}
        with self.assertRaises(ValueError):
            validate({"pack.json":json.dumps(doc).encode()})

    def test_roundtrip_and_determinism(self):
        for example in sorted((DOC/"examples").iterdir()):
            with self.subTest(example=example.name):
                files=read_files(example)
                a=self.tmp/(example.name+".zip")
                b=a.with_suffix(".copy")
                pack(files,a)
                pack(dict(reversed(list(files.items()))),b)
                self.assertEqual(a.read_bytes(),b.read_bytes())
                self.assertEqual(read_files(a),files)
                self.assertEqual(validate(read_files(a)),validate(files))
                with self.assertRaises(FileExistsError):
                    pack(files,a)

    def test_directory_offsets(self):
        # Model the classic ZIP offsets used before Android ZipFile indexing.
        files=read_files(DOC/"examples/aurora")
        for method in (zipfile.ZIP_STORED,zipfile.ZIP_DEFLATED):
            path=self.tmp/f"{method}.zip"
            with zipfile.ZipFile(path,"w",method) as z:
                z.comment=b"creator"
                for name,data in files.items():
                    z.writestr(name,data)
            data=path.read_bytes()
            stop=data.rindex(b"PK\x05\x06")
            count,length,offset=struct.unpack_from("<HII",data,stop+10)
            self.assertEqual(offset+length,stop)
            for _ in range(count):
                self.assertEqual(data[offset:offset+4],b"PK\x01\x02")
                n,extra,comment=struct.unpack_from("<HHH",data,offset+28)
                local=struct.unpack_from("<I",data,offset+42)[0]
                name=data[offset+46:offset+46+n]
                self.assertEqual(struct.unpack_from("<H",data,local+26)[0],n)
                self.assertEqual(data[local+30:local+30+n],name)
                offset+=46+n+extra+comment
            self.assertEqual(offset,stop)
            self.assertEqual(read_files(path),files)
            path.write_bytes(data.replace(b"pack.json",b"oops.json",1))
            with self.assertRaises(zipfile.BadZipFile):
                read_files(path)

    def test_archive_boundaries(self):
        path=self.tmp/"bad.zip"
        for names in [[],["../pack.json"],["/pack.json"],["pack.json","pack.json"],["a\\b.png"],
                      ["pack.json"]+[f"{i}.js" for i in range(12)]]:
            with warnings.catch_warnings(),zipfile.ZipFile(path,"w") as z:
                warnings.simplefilter("ignore",UserWarning)
                for name in names:
                    z.writestr(name,b"{}")
            with self.assertRaises(ValueError):
                read_files(path)
        with zipfile.ZipFile(path,"w",zipfile.ZIP_DEFLATED) as z:
            z.writestr("pack.json",b"x"*32769)
        with self.assertRaises(ValueError):
            read_files(path)
        with zipfile.ZipFile(path,"w") as z:
            z.writestr("pack.json",b"sample")
        for data in [path.read_bytes().replace(b"sample",b"tamper"),b"PK\x03\x04",path.read_bytes()[:-8]]:
            path.write_bytes(data)
            with self.assertRaises((ValueError,zipfile.BadZipFile)):
                read_files(path)

    def test_references_and_markup(self):
        files=read_files(DOC/"examples/aurora")
        for changes in [{"scene.js":b'fetch("https://example.invalid")'},{"scene.js":files["scene.js"]*2},
                        {"scene.css":b"@import url(x)"},{"scene.html":b"<script/>"},{"extra.png":b"x"},
                        {"pack.json":b'{"api":1,"api":1,"id":"a","version":1,"layout":{"preset":"nine"}}'}]:
            with self.assertRaises(ValueError):
                validate({**files,**changes})
        del files["scene.js"]
        with self.assertRaises(ValueError):
            validate(files)
        tide=read_files(DOC/"examples/tide")
        tide["tide.html"]+=b" "
        with self.assertRaisesRegex(ValueError,"unreviewed"):
            validate(tide)

    def test_manifest_boundaries(self):
        base={"api":2,"id":"demo","version":1}
        for change in [{"pattern":{"tint":"#cc0000"}},{"pages":{"minimal9":{"preset":"qwerty"}}},
                       {"pages":{"numbers":{"rows":[{"keys":["1","⌫","ABC","↵"]}]}}},
                       {"pattern":{"marks":{"Paste":"★"}}},{"pattern":{"icons":{"a":"../t.png"}}},
                       {"api":1,"pages":{"full":{"preset":"nine"}}}]:
            with self.assertRaises(ValueError):
                validate({"pack.json":json.dumps({**base,**change}).encode()})
        demo=json.loads((DOC/"examples/contrast/pack.json").read_text(encoding="utf-8"))
        demo["keys"]["styles"]["↵"]["radius"]=25
        with self.assertRaises(ValueError):
            validate({"pack.json":json.dumps(demo).encode()})

    def test_invalid_media(self):
        for name,data,kind in [("x.mp4",b"\0\0\0\x0cftypisom","video"),
                               ("x.png",b"\x89PNG\r\n\x1a\n","image"),("x.jpg",b"\xff\xd8\xff","image")]:
            doc={"api":2,"id":"demo","version":1,"background":{"type":kind,"src":name}}
            with self.assertRaises(ValueError):
                validate({"pack.json":json.dumps(doc).encode(),name:data})

    def test_symlink(self):
        (self.tmp/"pack.json").symlink_to(DOC/"examples/pages/pack.json")
        with self.assertRaises(ValueError):
            read_files(self.tmp)


if __name__=="__main__":
    unittest.main()
