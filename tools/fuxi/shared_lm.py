"""Offline FXT2 causal LM trainer. NumPy only; matches NextTransformer.kt."""
import argparse
import collections
import hashlib
import json
import struct
import time
from pathlib import Path

import numpy as np

D, N, H = 64, 16, 4


def softmax(x):
    y = np.exp(x - x.max(-1, keepdims=True))
    return y / y.sum(-1, keepdims=True)


class Model:
    def __init__(self, vocab, depth, rng):
        self.vocab = vocab
        self.ids = {w: i for i, w in enumerate(vocab) if len(w) == 1}
        self.depth = depth
        self.p = {}
        self.g = {}
        def weight(name, out, width):
            self.p[name] = rng.normal(0, width ** -.5, (out, width)).astype('f')
        def linear(name, out, width):
            weight(name, out, width)
            self.p[name+'b'] = np.zeros(out, 'f')
        weight('emb', len(vocab), D)
        weight('pos', N, D)
        for i in range(depth):
            for name, out, width in [('qkv', 3*D, D), ('proj', D, D), ('norm', D, 0),
                                     ('up', 2*D, D), ('down', D, 2*D), ('end', D, 0)]:
                key = str(i)+name
                if width:
                    linear(key, out, width)
                else:
                    self.p[key] = np.ones(D, 'f')
                    self.p[key+'b'] = np.zeros(D, 'f')
        linear('out', len(vocab), D)
        # Multi-character vocabulary entries supply boundaries, not training targets.
        self.p['outb'][len(self.ids):] = -80

    def encode(self, left):
        return [0]*6 + [self.ids.get(c, 0) for c in left[-10:].rjust(10, '_')]

    def run(self, tokens, targets=None):
        p, g = self.p, self.g
        def linear(k, x):
            def back(d):
                g[k] = d.reshape(-1, d.shape[-1]).T @ x.reshape(-1, x.shape[-1])
                g[k+'b'] = d.reshape(-1, d.shape[-1]).sum(0)
                return d @ p[k]
            return x @ p[k].T + p[k+'b'], back

        def norm(k, x):
            z = x - x.mean(-1, keepdims=True)
            inv = 1/np.sqrt((z*z).mean(-1, keepdims=True)+1e-5)
            y = z*inv
            def back(d):
                g[k] = (d*y).sum((0, 1))
                g[k+'b'] = d.sum((0, 1))
                a = d*p[k]
                return inv*(a-a.mean(-1, keepdims=True)-y*(a*y).mean(-1, keepdims=True))
            return y*p[k]+p[k+'b'], back

        def block(i, x):
            t, dt = linear(i+'qkv', x)
            q, k, v = t.reshape(-1, N, 3, H, D//H).transpose(2, 0, 3, 1, 4)
            scores = (q @ k.swapaxes(-1, -2))*.25
            scores[..., np.triu(np.ones((N,N), bool), 1)] = -np.inf
            a = softmax(scores)
            def join(m):
                return m.transpose(0, 2, 1, 3).reshape(-1, N, D)
            z, dz = linear(i+'proj', join(a @ v))
            y, dy = norm(i+'norm', x+z)
            u, du = linear(i+'up', y)
            f, df = linear(i+'down', np.maximum(u, 0))
            out, dout = norm(i+'end', y+f)
            def back(d):
                b = dout(d)
                c = dy(b+du(df(b)*(u>0)))
                h = dz(c).reshape(-1, N, H, D//H).transpose(0, 2, 1, 3)
                da = h @ v.swapaxes(-1, -2)
                ds = .25*a*(da-(a*da).sum(-1, keepdims=True))
                return c+dt(np.concatenate([join(ds@k), join(ds.swapaxes(-1,-2)@q),
                                             join(a.swapaxes(-1,-2)@h)], -1))
            return out, back

        x = p['emb'][tokens]+p['pos']
        tape = []
        for i in range(self.depth):
            x, back = block(str(i), x)
            tape.append(back)
        logits, back = linear('out', x[:, -1])
        prob = softmax(logits)
        if targets is None:
            return prob
        rows = np.arange(len(tokens))
        loss = -np.log(prob[rows, targets].clip(1e-30)).mean()
        prob[rows, targets] -= 1
        d = np.zeros_like(x)
        d[:, -1] = back(prob/len(tokens))
        for back in reversed(tape):
            d = back(d)
        g['pos'] = d.sum(0)
        g['emb'] = np.zeros_like(p['emb'])
        np.add.at(g['emb'], tokens, d)
        return float(loss)

    def export(self, path):
        data = bytearray(struct.pack('<4sII', b'FXT2', len(self.vocab), self.depth))
        for w in self.vocab:
            raw = w.encode()
            data.extend(bytes([len(raw)])+raw)
        for x in self.p.values():
            if not np.isfinite(x).all():
                raise ValueError('non-finite checkpoint')
            data.extend(x.astype('<f4').tobytes())
        if len(data)>5_000_000:
            raise ValueError('超过伏羲 5 MB 导入上限，请降低词表上限')
        with path.open('xb') as f:
            f.write(data)
        print(path, len(data), hashlib.sha256(data).hexdigest())


def preferences(path):
    """Replay explicit labels only. Undo retracts an exact prior event."""
    active, seen = {}, set()
    for line in path.read_text('utf8').splitlines():
        if not line.strip():
            continue
        row = json.loads(line)
        uid, kind = row['id'], row['kind']
        if not isinstance(uid,str) or not uid or uid in seen:
            raise ValueError('missing or duplicate event ID')
        seen.add(uid)
        if kind in ('undo','correct'):
            old = active.pop(row['target'])
            if kind == 'undo':
                continue
            if row['left'] != old['left'] or row['chosen'] == old['chosen']:
                raise ValueError('correction does not match the original context')
        if kind not in ('lock','pick','correct'):
            raise ValueError('unknown preference')
        left, word = row['left'], row['chosen']
        if not (isinstance(left,str) and isinstance(word,str) and len(left)<=10 and
                1<=len(word)<=6 and all('一'<=c<='鿿' for c in left+word)):
            raise ValueError('invalid label')
        active[uid] = row
    return list(active.values())


def preference_rows(model, events):
    rows = []
    for row in events:
        left, word = row['left'], row['chosen']
        if any(c not in model.ids for c in word):
            raise ValueError('preference target missing from training vocabulary')
        for i,c in enumerate(word):
            rows.extend([model.encode(left+word[:i])+[model.ids[c]]] *
                        (1 if row['kind']=='pick' else 3))
    return np.asarray(rows,dtype=np.int32)


def evaluate(model, path):
    rows = [json.loads(line) for line in path.read_text('utf8').splitlines() if line.strip()]
    for row in rows:
        options = row['options']
        if not (2<=len(options)<=8 and row['gold'] in options and
                all(1<=len(w)<=6 and all(c in model.ids and c!='_' for c in w) for w in options)):
            raise ValueError('invalid evaluation options')
    def rank(row):
        def score(word):
            data = [model.encode(row['left']+word[:i]) for i in range(len(word))]
            probs = model.run(np.array(data))
            return np.mean([np.log(max(probs[i,model.ids[c]],1e-30)) for i,c in enumerate(word)])
        return max(row['options'],key=score)
    print('same-span top1 baseline/model',sum(r['gold']==r['options'][0] for r in rows),
          sum(r['gold']==rank(r) for r in rows),'of',len(rows))


def main():
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument('corpus', type=Path)
    cli.add_argument('output', type=Path)
    cli.add_argument('--steps', type=int, default=60)
    cli.add_argument('--batch', type=int, default=16)
    cli.add_argument('--depth', type=int, choices=[2,3,4], default=2)
    cli.add_argument('--limit', type=int, default=6000)
    cli.add_argument('--lr', type=float, default=.003)
    cli.add_argument('--seed', type=int, default=17)
    cli.add_argument('--feedback', type=Path)
    cli.add_argument('--eval', type=Path)
    args = cli.parse_args()
    if not (1<=args.batch<=512 and 6<=args.limit<=8192 and args.steps>0 and 0<args.lr<=.1):
        cli.error('invalid training options')
    checkpoint = args.output.with_suffix('.npz')
    if args.feedback and args.batch<4:
        cli.error('feedback requires batch >= 4')
    if args.output.suffix!='.bin' or checkpoint.exists() or args.output.exists():
        cli.error('use a new .bin filename with no existing sibling .npz')
    groups = collections.defaultdict(list)
    for line in args.corpus.read_text('utf8').splitlines():
        if not line.strip():
            continue
        row = json.loads(line)
        words = row['words']
        if row['split'] not in ('train','valid') or not isinstance(words,list) or not words or not all(
            isinstance(w,str) and w and all('一'<=c<='鿿' for c in w) for w in words):
            cli.error('expected split=train/valid and nonempty Chinese words')
        groups[row['split']].append(words)
    chars = collections.Counter(c for row in groups['train'] for w in row for c in w)
    terms = collections.Counter(w for row in groups['train'] for w in row if 2<=len(w)<=6)
    vocab = ['_']+[w for w,_ in chars.most_common()+terms.most_common()][:args.limit-1]
    if len(vocab)<6:
        cli.error('need at least five distinct tokens')
    rng = np.random.default_rng(args.seed)
    model = Model(vocab, args.depth, rng)
    def dataset(split):
        samples = []
        for words in groups[split]:
            text = ''.join(words)
            for j,c in enumerate(text):
                if c in model.ids:
                    samples.append(model.encode(text[max(0,j-10):j])+[model.ids[c]])
        if not samples:
            cli.error('no in-vocabulary samples: '+split)
        return np.asarray(samples, dtype=np.int32)
    train, valid = dataset('train'), dataset('valid')
    extra = preference_rows(model,preferences(args.feedback)) if args.feedback else []
    m, v = {}, {}
    start = time.perf_counter()
    for step in range(1,args.steps+1):
        batch = train[rng.integers(len(train), size=args.batch)]
        if len(extra) and args.batch>=4:
            n = args.batch//4
            batch[:n] = extra[rng.integers(len(extra),size=n)]
        loss = model.run(batch[:,:-1],batch[:,-1])
        for k,x in model.p.items():
            g = model.g[k]
            m[k] = .9*m.get(k,0)+.1*g
            v[k] = .999*v.get(k,0)+.001*g*g
            x -= args.lr*(m[k]/(1-.9**step))/(np.sqrt(v[k]/(1-.999**step))+1e-8)
        if step in (1,args.steps):
            print('step',step,'loss',loss)
    with checkpoint.open('xb') as f:
        np.savez(f, vocab=vocab, depth=args.depth, **model.p)
    with np.load(checkpoint,allow_pickle=False) as saved:
        restored = Model(saved['vocab'].tolist(),int(saved['depth']),rng)
        for key in restored.p:
            restored.p[key][:] = saved[key]
    np.testing.assert_array_equal(model.run(valid[:4,:-1]),restored.run(valid[:4,:-1]))
    hits = np.zeros(2)
    for j in range(0,len(valid),64):
        b = valid[j:j+64]
        probs = restored.run(b[:,:-1])
        top = np.argsort(-probs,axis=1)[:,:5]
        hits += [np.sum(top[:,0]==b[:,-1]),np.sum((top==b[:, -1:]).any(1))]
    print('validation in-vocab chars',len(valid),'top1/top5',hits/len(valid),'elapsed',time.perf_counter()-start)
    if args.eval:
        evaluate(restored,args.eval)
    restored.export(args.output)


if __name__=='__main__':
    main()
