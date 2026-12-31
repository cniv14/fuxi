"""Offline FXT2 causal LM trainer. NumPy only; matches NextTransformer.kt."""
import argparse
import collections
import hashlib
import json
import io
import os
import tempfile
import zipfile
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

    def run(self, tokens, targets=None, pair=None):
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
        logp = np.log(prob[rows, targets].clip(1e-30))
        size = len(tokens)
        if pair:
            good,bad,weight = pair
            size -= good+bad
        loss = -logp[:size].mean()
        scale = np.full(len(tokens),1/size,dtype=prob.dtype)
        if pair:
            # -log sigmoid(mean log P(chosen) - mean log P(explicitly corrected))
            delta = logp[size:size+good].mean()-logp[-bad:].mean()
            loss += weight*np.logaddexp(0.,-delta)
            factor = weight*np.exp(-np.logaddexp(0.,delta))
            scale[size:size+good] = factor/good
            scale[-bad:] = -factor/bad
        prob[rows, targets] -= 1
        d = np.zeros_like(x)
        d[:, -1] = back(prob*scale[:,None] if pair else prob/len(tokens))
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
        if len(data)>100*1024*1024:
            raise ValueError('超过伏羲 100 MiB 导入上限，请降低词表上限')
        # As with checkpoints, expose the final name only for a complete file.
        with tempfile.TemporaryDirectory(dir=path.parent) as tmp:
            stage = Path(tmp)/'model.bin'
            with stage.open('xb') as f:
                if f.write(data) != len(data):
                    raise OSError('FXT2 写入不完整')
            if stage.read_bytes() != data:
                raise OSError('FXT2 写后校验失败')
            os.link(stage, path)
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
            row['replaced'] = old['chosen']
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


def evaluation_rows(model, path):
    rows = []
    with path.open('rb') as stream:
        for number, line in enumerate(stream, 1):
            if not line.strip():
                continue
            try:
                row = json.loads(line.decode('utf8'))
            except (ValueError, RecursionError):
                raise ValueError(f'eval line {number}: invalid UTF-8 JSON') from None
            options = row.get('options') if isinstance(row, dict) else None
            if not (isinstance(options, list) and 2 <= len(options) <= 8
                    and isinstance(row.get('left'), str) and row.get('gold') in options
                    and all(isinstance(w, str) and 1 <= len(w) <= 6
                            and all(c in model.ids and c != '_' for c in w) for w in options)
                    and len(set(options)) == len(options)):
                raise ValueError(f'eval line {number}: expected left, distinct in-vocabulary options and matching gold')
            rows.append(row)
    if not rows:
        raise ValueError('empty evaluation')
    return rows


def evaluate(model, rows):
    def rank(row):
        def score(word):
            data = [model.encode(row['left']+word[:i]) for i in range(len(word))]
            probs = model.run(np.array(data))
            return np.mean([np.log(max(probs[i,model.ids[c]],1e-30)) for i,c in enumerate(word)])
        return max(row['options'],key=score)
    hits = sum(r['gold']==rank(r) for r in rows)
    print('same-span top1 baseline/model',sum(r['gold']==r['options'][0] for r in rows),hits,'of',len(rows))
    return hits


def metrics(model, valid, evaluation):
    hits = np.zeros(2, dtype=int)
    for j in range(0,len(valid),64):
        b = valid[j:j+64]
        top = np.argsort(-model.run(b[:,:-1]),axis=1)[:,:5]
        hits += [np.sum(top[:,0]==b[:,-1]),np.sum((top==b[:, -1:]).any(1))]
    print('validation in-vocab chars',len(valid),'top1/top5',hits/len(valid))
    return hits.tolist()+([evaluate(model,evaluation)] if evaluation else [])


def digest(arrays):
    h = hashlib.sha256()
    for name,x in sorted(arrays.items()):
        h.update(json.dumps([name,x.dtype.str,x.shape]).encode())
        h.update(x.tobytes())
    return h.hexdigest()


def restore(path, model, config, rng, tune=False):
    # Read a bounded snapshot. Never deserialize Python objects.
    limit = 32*1024*1024
    with path.open('rb') as f:
        raw = f.read(limit+1)
    if len(raw)>limit:
        raise ValueError('oversized checkpoint')
    keys = {prefix+k for prefix in ('','m_','v_') for k in model.p} | {'vocab','depth','state','checksum'}
    with zipfile.ZipFile(io.BytesIO(raw)) as archive:
        if (len(archive.infolist())!=len(keys) or set(archive.namelist())!={k+'.npy' for k in keys}
                or any(x.compress_type!=zipfile.ZIP_STORED for x in archive.infolist())):
            raise ValueError('unsupported checkpoint (legacy weights lack Adam/RNG state)')
    with np.load(io.BytesIO(raw),allow_pickle=False) as z:
        data = {k:z[k] for k in keys}
    if data.pop('checksum').item()!=digest(data):
        raise ValueError('damaged checkpoint')
    state = json.loads(data['state'].item())
    original = state['config']
    if tune:
        original = dict(original, **{k:config[k] for k in ('feedback','lr','batch','seed','pair_weight')})
    if original!=config or data['vocab'].tolist()!=model.vocab or data['depth'].item()!=model.depth:
        raise ValueError('corpus, vocabulary or training settings changed')
    if type(state['step'])!=int or state['step']<1:
        raise ValueError('invalid step')
    m, v = {}, {}
    for k,x in model.p.items():
        for a in (data[k],data['m_'+k],data['v_'+k]):
            if a.shape!=x.shape or a.dtype!=x.dtype or not np.isfinite(a).all():
                raise ValueError('invalid tensor '+k)
        x[:] = data[k]
        m[k],v[k] = data['m_'+k],data['v_'+k]
        if (v[k]<0).any():
            raise ValueError('negative Adam variance')
    if tune:
        return 0,{},{}
    rng.bit_generator.state = state['rng']
    return state['step'],m,v


def snapshot(path, model, config, rng, step, m, v):
    state = dict(config=config,step=step,rng=rng.bit_generator.state)
    arrays = dict(model.p, vocab=np.asarray(model.vocab), depth=np.asarray(model.depth),
                  state=np.asarray(json.dumps(state,sort_keys=True)))
    for k in model.p:
        arrays['m_'+k],arrays['v_'+k] = m[k],v[k]
    # Link only after writing and verifying. Existing runs are never replaced.
    with tempfile.TemporaryDirectory(dir=path.parent) as tmp:
        stage = Path(tmp)/'model.npz'
        np.savez(stage,checksum=digest(arrays),**arrays)
        restored = Model(model.vocab,model.depth,np.random.default_rng(0))
        restore(stage,restored,config,np.random.default_rng(0))
        os.link(stage,path)
    return restored


def fingerprint(path):
    return hashlib.sha256(path.read_bytes()).hexdigest() if path else None


def corpus_rows(path):
    with path.open('rb') as stream:
        for number, raw in enumerate(stream, 1):
            if not raw.strip():
                continue
            try:
                row = json.loads(raw.decode('utf8'))
            except (ValueError, RecursionError):
                raise ValueError(f'line {number}: invalid UTF-8 JSON') from None
            words = row.get('words') if isinstance(row,dict) else None
            if not isinstance(words,list) or not words or not all(
                    isinstance(w,str) and w and all('一'<=c<='鿿' for c in w) for w in words):
                raise ValueError(f'line {number}: expected nonempty Chinese words')
            if 'doc' in row and (not isinstance(row['doc'],str) or not row['doc'].strip()
                                 or row['doc'].strip()!=row['doc'] or not row['doc'].isprintable()):
                raise ValueError(f'line {number}: invalid doc')
            yield number,row


def vocabulary(groups, limit):
    chars = collections.Counter(c for row in groups['train'] for w in row for c in w)
    terms = collections.Counter(w for row in groups['train'] for w in row if 2<=len(w)<=6)
    return ['_']+[w for w,_ in chars.most_common()+terms.most_common()][:limit-1]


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
    source = cli.add_mutually_exclusive_group()
    source.add_argument('--resume',type=Path)
    source.add_argument('--finetune',type=Path)
    cli.add_argument('--save-every',type=int,default=0)
    cli.add_argument('--pair-weight',type=float,default=0.)
    args = cli.parse_args()
    if not 0<=args.pair_weight<=1:
        cli.error('pair weight must be in [0,1]')
    if args.save_every<0 or (args.finetune and not (args.feedback and args.eval)):
        cli.error('finetune needs --feedback and --eval; save interval must be nonnegative')
    config = dict(version=1,pair_weight=args.pair_weight,corpus=fingerprint(args.corpus),feedback=fingerprint(args.feedback),
                  depth=args.depth,batch=args.batch,lr=args.lr,limit=args.limit,seed=args.seed)
    if not (1<=args.batch<=512 and 6<=args.limit<=201600 and args.steps>0 and 0<args.lr<=.1):
        cli.error('invalid training options')
    checkpoint = args.output.with_suffix('.npz')
    if args.feedback and args.batch<4:
        cli.error('feedback requires batch >= 4')
    if args.output.suffix!='.bin' or checkpoint.exists() or args.output.exists():
        cli.error('use a new .bin filename with no existing sibling .npz')
    groups = collections.defaultdict(list)
    documents, sentences = {}, {}
    try:
        for number, row in corpus_rows(args.corpus):
            split, words = row.get('split'), row['words']
            if split not in ('train','valid'):
                raise ValueError(f'line {number}: expected split=train/valid')
            for index, key in ((documents,row.get('doc')), (sentences,''.join(words))):
                if key is not None and index.setdefault(key,split) != split:
                    raise ValueError(f'line {number}: document or sentence overlaps train and valid')
            groups[split].append(words)
    except ValueError as error:
        cli.error(str(error))
    del documents, sentences
    vocab = vocabulary(groups,args.limit)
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
    total = sum(len(w) for row in groups['valid'] for w in row)
    print('validation chars', total, 'out-of-vocabulary', total-len(valid))
    events = preferences(args.feedback) if args.feedback else []
    extra = preference_rows(model,events)
    pairs = []
    if args.pair_weight:
        for event in events:
            if event['kind']=='correct':
                pairs.append(tuple(preference_rows(model,[dict(event,kind='pick',chosen=event[k])])
                                   for k in ('chosen','replaced')))
        if not pairs:
            cli.error('pair loss requires an active explicit correction')
    if config['corpus']!=fingerprint(args.corpus) or config['feedback']!=fingerprint(args.feedback):
        cli.error('dataset changed while reading')
    # Freeze one comparison set before training or writing any checkpoint.
    try:
        evaluation = evaluation_rows(model,args.eval) if args.eval else None
    except (ValueError, OSError) as error:
        cli.error(str(error))
    initial, m, v = 0, {}, {}
    baseline = None
    if args.resume or args.finetune:
        initial,m,v = restore(args.resume or args.finetune,model,config,rng,bool(args.finetune))
        if args.finetune and not len(extra):
            cli.error('no active feedback')
        print('source step',initial,'(finetune resets optimizer)' if args.finetune else '')
        baseline = metrics(model,valid,evaluation)
    end = initial+args.steps
    start = time.perf_counter()
    for step in range(initial+1,end+1):
        batch = train[rng.integers(len(train), size=args.batch)]
        if len(extra) and args.batch>=4:
            n = args.batch//4
            batch[:n] = extra[rng.integers(len(extra),size=n)]
        pair = None
        if pairs:
            good,bad = pairs[rng.integers(len(pairs))]
            batch = np.concatenate((batch,good,bad))
            pair = len(good),len(bad),args.pair_weight
        loss = model.run(batch[:,:-1],batch[:,-1],pair)
        for k,x in model.p.items():
            g = model.g[k]
            m[k] = .9*m.get(k,0)+.1*g
            v[k] = .999*v.get(k,0)+.001*g*g
            x -= args.lr*(m[k]/(1-.9**step))/(np.sqrt(v[k]/(1-.999**step))+1e-8)
        if step in (initial+1,end):
            print('step',step,'loss',loss)
        if args.save_every and step%args.save_every==0 and step<end:
            snapshot(checkpoint.with_suffix('.step%d.npz'%step),model,config,rng,step,m,v)
    restored = snapshot(checkpoint,model,config,rng,end,m,v)
    np.testing.assert_array_equal(model.run(valid[:4,:-1]),restored.run(valid[:4,:-1]))
    result = metrics(restored,valid,evaluation)
    if baseline is not None:
        print('hits before/after',baseline,result)
        print('gate: KEEP SOURCE' if any(a<b for a,b in zip(result,baseline)) else 'gate: no measured drop')
    print('elapsed',time.perf_counter()-start)
    restored.export(args.output)


if __name__=='__main__':
    main()
