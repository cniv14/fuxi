"""CLI regression, no Android dependencies or private data."""
from pathlib import Path
import os
import subprocess
import sys
import tempfile
import numpy as np


def main(root):
    here = Path(__file__).resolve().parent
    corpus = here/'shared_demo.jsonl'
    feedback = here/'shared_feedback.jsonl'
    def run(name, *args, fail=False, data=corpus):
        output = root/(name+'.bin')
        result = subprocess.run([sys.executable,here/'shared_lm.py',data,output,
            '--eval',here/'shared_holdout.jsonl',*args],env=dict(os.environ,OPENBLAS_NUM_THREADS='1'),
            text=True,capture_output=True)
        if fail:
            assert result.returncode and not output.exists() and not output.with_suffix('.npz').exists(), result
        else:
            assert not result.returncode, result.stderr
            print(name, *[s for s in result.stdout.splitlines() if s.startswith(('hits','gate','validation'))])
        return output
    def equal(a,b):
        assert a.read_bytes()==b.read_bytes()
        with np.load(a.with_suffix('.npz')) as x, np.load(b.with_suffix('.npz')) as y:
            assert set(x.files)==set(y.files)
            for key in x.files:
                np.testing.assert_array_equal(x[key],y[key])
            print('exact tensors and state:',len(x.files))
    full = run('base','--save-every','20')
    checkpoint = root/'base.step20.npz'
    original = checkpoint.read_bytes()
    equal(full,run('split','--resume',checkpoint,'--steps','40'))
    settings = ['--feedback',feedback,'--lr','.0001','--pair-weight','.1']
    tuned = run('tuned','--finetune',root/'base.npz','--steps','8','--save-every','3',*settings)
    equal(tuned,run('continued','--resume',root/'tuned.step3.npz','--steps','5',*settings))
    changed = root/'changed.jsonl'
    changed.write_bytes(corpus.read_bytes()+b'\n')
    run('changed','--resume',checkpoint,data=changed,fail=True)
    for option,value in [('--depth','3'),('--batch','8'),('--feedback',feedback)]:
        run('invalid','--resume',checkpoint,option,value,fail=True)
    damaged = root/'damaged.npz'
    damaged.write_bytes(original[:-128])
    run('truncated','--resume',damaged,fail=True)
    with np.load(checkpoint) as z:
        d = dict(z)
    d['emb'][0,0] += 1
    np.savez(damaged,**d)
    run('tampered','--resume',damaged,fail=True)
    with np.load(checkpoint) as z:
        np.savez(damaged, vocab=z["vocab"], depth=z["depth"], emb=z["emb"])
    run("legacy","--resume",damaged,fail=True)
    collision = root/"existing.npz"
    collision.write_bytes(original)
    attempt = subprocess.run([sys.executable,here/"shared_lm.py",corpus,root/"existing.bin"],capture_output=True)
    assert attempt.returncode and collision.read_bytes()==original and not (root/"existing.bin").exists()
    assert checkpoint.read_bytes()==original
    print('resume rejection checks passed')


if __name__=='__main__':
    with tempfile.TemporaryDirectory() as tmp:
        main(Path(tmp))
