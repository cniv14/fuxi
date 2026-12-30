import json
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path


class CorpusTest(unittest.TestCase):
    def test_cli(self):
        root = Path(__file__).resolve().parent
        with tempfile.TemporaryDirectory() as tmp:
            def run(script, *args, ok=True):
                p = subprocess.run([sys.executable,'-B',root/script,*args], cwd=tmp,
                                   capture_output=True, text=True)
                self.assertEqual(p.returncode, 0 if ok else 2, p.stderr)
                return p.stdout if ok else p.stderr

            demo = root/'shared_demo.jsonl'
            evaluation = Path(tmp)/'eval.jsonl'
            for options in (['苹果','苹果'], '苹果', ['苹果',None]):
                row = dict(left='天气', options=options, gold='苹果')
                evaluation.write_text('\n'+json.dumps(row), encoding='utf8')
                err = run('shared_lm.py',demo,'invalid.bin','--steps','1','--save-every','1',
                          '--eval',evaluation,ok=False)
                self.assertIn('eval line 2',err)
                self.assertFalse((Path(tmp)/'invalid.npz').exists())
                self.assertFalse((Path(tmp)/'invalid.bin').exists())
            out = run('shared_lm.py',demo,'valid.bin','--steps','1','--eval',root/'shared_eval.jsonl')
            self.assertIn('same-span top1 baseline/model',out)

            src = root/'shared_sources.jsonl'
            def prepare(source, target, ok=True):
                return run('prepare_shared.py',source,target,'--valid-percent','20',ok=ok)

            self.assertIn('train 2 valid 2 duplicates 1 valid OOV 2/8',prepare(src,'data'))
            original = (Path(tmp)/'data').read_bytes()
            other = Path(tmp)/'other'
            other.write_bytes(b'\n'.join(reversed(src.read_bytes().splitlines())))
            prepare(other,'reverse')
            self.assertEqual(original,(Path(tmp)/'reverse').read_bytes())
            prepare(src,'data',False)
            self.assertEqual(original,(Path(tmp)/'data').read_bytes())
            self.assertIn('out-of-vocabulary 2',run('shared_lm.py','data','tiny.bin','--steps','3'))
            self.assertTrue((Path(tmp)/'tiny.bin').read_bytes().startswith(b'FXT2'))
            for extra in [dict(split='valid',words=['今天天气晴朗']),
                          dict(split='train',doc=next(r['doc'] for r in map(json.loads,original.splitlines()) if r['split']=='valid'),words=['彩虹'])]:
                other.write_bytes(original+json.dumps(extra).encode())
                self.assertIn('overlaps',run('shared_lm.py','other','bad.bin','--steps','1',ok=False))
                self.assertFalse((Path(tmp)/'bad.npz').exists())
            for raw in (b'{}',b'\xff',b'{"words":["private"]}',src.read_bytes().splitlines()[0]):
                other.write_bytes(raw)
                self.assertNotIn('private',prepare(other,'bad',False))
                self.assertFalse((Path(tmp)/'bad').exists())


if __name__ == '__main__':
    unittest.main()
