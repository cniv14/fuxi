"""Exercise the actual dictionary CLI in a disposable source tree."""
from pathlib import Path
import hashlib
import json
import shutil
import subprocess
import sys
import tempfile
import unittest


class DictionaryBuild(unittest.TestCase):
    def test_failed_batch_keeps_all_installed_files(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            scripts = root / "tools/fuxi"
            scripts.mkdir(parents=True)
            for name in ("compile_dicts.py", "natural.py"):
                shutil.copy(Path(__file__).with_name(name), scripts)
            wubi = root / "vendor/wubi86-jidian/wubi86_jidian.dict.yaml"
            wubi.parent.mkdir(parents=True)
            english = root / "english.yaml"
            cn = root / "cn_dicts"
            cn.mkdir()
            header = "---\nversion: 1\n...\n"
            def write(path, body):
                path.write_bytes((header + body).replace("\n", "\r\n").encode("utf-8-sig"))
            write(wubi, "你\twq\n")
            write(english, "hello\thello\n")
            for name in ("8105", "41448", "GB18030-2022", "base", "ext", "others", "corrections"):
                write(cn / (name + ".dict.yaml"), "你\tni\n")
            def run():
                return subprocess.run([sys.executable, "-B", scripts / "compile_dicts.py",
                                       root, english, root], capture_output=True)
            run().check_returncode()
            raw = root / "app/src/main/res/raw"
            manifest = scripts / "manifest.json"
            def snapshot():
                return {f.name: f.read_bytes() for f in [*raw.iterdir(), manifest]}
            before = snapshot()
            self.assertEqual(before["fuxi_natural.fxd"][:4], b"FXZ1")
            write(wubi, "好\tvbg\n")
            base = cn / "base.dict.yaml"
            write(base, "超\t" + "a"*256 + "\n")
            self.assertNotEqual(run().returncode, 0)
            self.assertEqual(snapshot(), before)
            write(base, "好\thao\n")
            write(english, "")
            self.assertNotEqual(run().returncode, 0)
            self.assertEqual(snapshot(), before)
            write(english, "world\tworld\n")
            # Simulate Windows denying replacement of a file in use, after
            # earlier outputs have already been installed.
            locked = """
from pathlib import Path
import runpy, sys
sys.path.insert(0, str(Path(sys.argv[1]).parent))
replace = Path.replace
def deny(self, target):
    if Path(target).name == 'fuxi_pinyin.fxd':
        raise PermissionError('locked fixture')
    return replace(self, target)
Path.replace = deny
sys.argv.pop(0)
runpy.run_path(sys.argv[0], run_name='__main__')
"""
            failed = subprocess.run([sys.executable, "-B", "-c", locked, scripts / "compile_dicts.py",
                                     root, english, root], capture_output=True)
            self.assertNotEqual(failed.returncode, 0)
            self.assertIn(b"locked fixture", failed.stderr)
            self.assertEqual(snapshot(), before)
            both = locked.replace("if Path(target).name", "if self.parent.name.startswith('.previous-') or Path(target).name")
            failed = subprocess.run([sys.executable, "-B", "-c", both, scripts / "compile_dicts.py",
                                     root, english, root], capture_output=True)
            self.assertNotEqual(failed.returncode, 0)
            backup, = raw.glob(".previous-*")
            for f in backup.iterdir():
                self.assertEqual(f.read_bytes(), before[f.name])
                f.replace(raw / f.name)
            backup.rmdir()
            self.assertEqual(snapshot(), before)
            run().check_returncode()
            after = snapshot()
            self.assertEqual(before.keys(), after.keys())
            self.assertTrue(all(before[k] != after[k] for k in before))
            for scheme, record in json.loads(after["manifest.json"]).items():
                ext = "fxd" if scheme == "pinyin" else "tsv"
                self.assertEqual(record["sha256"], hashlib.sha256(after[f"fuxi_{scheme}.{ext}"]).hexdigest())
