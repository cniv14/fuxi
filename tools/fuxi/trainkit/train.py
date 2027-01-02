"""FuxiLang FP32 trainer and exporter for Android. UTF-8 inputs."""
import argparse, json, math, random, struct, time
from collections import Counter
from pathlib import Path
import numpy as np
import torch
import torch.nn.functional as F
from torch import nn
from naming import param_label

SHAPES = {"4m": ("FXL1",192,[3]*6), "10m": ("FXC1",192,[8,9]*5),
          "25m": ("FXE1",384,[4]+[5]*9), "50m": ("FXF1",576,[4,5]*5),
          "75m": ("FXG1",768,[3]*4+[4]*6), "100m": ("FXD1",768,[5]*3+[6]*7)}
T=144
class Block(nn.Module):
    def __init__(self,d,r):
        super().__init__()
        self.ln=nn.LayerNorm(d)
        self.qkv=nn.Linear(d,3*d,bias=False)
        self.o=nn.Linear(d,d,bias=False)
        self.ff=nn.LayerNorm(d)
        self.up=nn.Linear(d,r*d,bias=False)
        self.down=nn.Linear(r*d,d,bias=False)
    def forward(self,x):
        q,k,v=self.qkv(self.ln(x)).reshape(len(x),x.size(1),3,-1,32).permute(2,0,3,1,4)
        a=F.scaled_dot_product_attention(q,k,v,is_causal=True)
        x=x+self.o(a.transpose(1,2).reshape_as(x))
        return x+self.down(F.relu(self.up(self.ff(x))))

class LM(nn.Module):
    def __init__(self,v,d,widths):
        super().__init__()
        self.emb=nn.Embedding(v,d)
        self.pos=nn.Embedding(T,d)
        self.blocks=nn.Sequential(*(Block(d,r) for r in widths))
        self.norm=nn.LayerNorm(d)
        self.head=nn.Linear(d,v,bias=False)
        nn.init.normal_(self.emb.weight,std=.12)
        nn.init.normal_(self.pos.weight,std=.025)
    def forward(self,x):
        return self.norm(self.blocks(self.emb(x)+self.pos.weight[:x.size(1)]))

def read_model(path):
    with path.open('rb') as f:
        magic,v,d,t,l=struct.unpack('<4s4I',f.read(20))
        shape=next((x for x in SHAPES.values() if x[0].encode()==magic),None)
        if not shape or (d,t,l)!=(shape[1],T,len(shape[2])) or not 64<=v<=16384:
            raise ValueError("Expected a supported 144-position FP32 .fxlm")
        chars=f.read(2*v).decode('utf-16le')
        if not chars.startswith('_^$?') or len(set(chars))!=v:
            raise ValueError("bad alphabet")
        m=LM(v,d,shape[2])
        for p in m.parameters():
            a=np.fromfile(f,dtype='<f4',count=p.numel())
            if a.size!=p.numel() or not np.isfinite(a).all():raise ValueError("invalid weights")
            p.data.copy_(torch.from_numpy(a).view_as(p))
        if f.read(1):raise ValueError("trailing data")
        return m,shape,chars

def save(m,shape,chars,path):
    tmp=path.with_suffix('.part')
    with tmp.open('wb') as f:
        f.write(struct.pack('<4s4I',shape[0].encode(),len(chars),shape[1],T,len(shape[2])))
        f.write(chars.encode('utf-16le'))
        for p in m.parameters():
            a=p.detach().cpu().numpy()
            if not np.isfinite(a).all() or abs(a).max()>128:raise ValueError("invalid weights")
            a.astype('<f4',copy=False).tofile(f)
    tmp.replace(path)
    print(path,flush=True)

def main():
    p=argparse.ArgumentParser()
    p.add_argument('--text',type=Path,nargs='+',required=True)
    src=p.add_mutually_exclusive_group(required=True)
    src.add_argument('--base',type=Path)
    src.add_argument('--size',choices=SHAPES)
    p.add_argument('--soft',type=Path)
    p.add_argument('--pairs',type=Path)
    p.add_argument('--steps',type=int,default=1000)
    p.add_argument('--batch',type=int,default=8)
    p.add_argument('--every',type=int,default=400)
    p.add_argument('--lr',type=float)
    p.add_argument('--device',default='cuda' if torch.cuda.is_available() else 'cpu')
    p.add_argument('--out',type=Path,default=Path('runs')/time.strftime('%Y%m%d-%H%M%S'))
    args=p.parse_args()
    if min(args.batch,args.steps,args.every)<1:p.error('positive batch, steps and every required')
    torch.set_num_threads(4)
    torch.manual_seed(92)
    rng=random.Random(92)
    if args.base:m,shape,chars=read_model(args.base)
    else:
        shape=SHAPES[args.size]
        chars=Path(__file__).with_name('alphabet.txt').read_text(encoding='utf8').rstrip('\r\n')
        m=LM(len(chars),shape[1],shape[2])
    ids={c:i for i,c in enumerate(chars) if i>=4}
    def encode(s):return [ids.get(c,3) for c in s.lower()]
    rows=[]
    for path in args.text:
        with path.open(encoding='utf-8-sig') as f:
            for line in f:
                s=line.strip()
                for j in range(0,len(s),128):
                    part=s[j:j+128]
                    rows.append([1]+encode(part)+([2] if j+128>=len(s) else []))
    if not rows:p.error("empty corpus")
    soft=[]
    if args.soft:
        with args.soft.open(encoding='utf-8-sig') as f:
            for line in f:
                s,items=json.loads(line)
                scores=Counter()
                for word,prob in items:
                    if word and 0<prob<=1 and word[0].lower() in ids:
                        scores[ids[word[0].lower()]]+=prob
                if scores:soft.append(([1]+encode(s[-128:]),scores))
        if not soft:p.error("no usable teacher probabilities")
    pairs=[]
    if args.pairs:
        with args.pairs.open(encoding='utf-8-sig') as f:
            for line in f:
                s,pos,neg=json.loads(line)
                a,b=encode(pos),encode(neg)
                if not a or not b or a==b or max(len(a),len(b))>128 or 3 in a+b:
                    raise ValueError("invalid or indistinguishable pair")
                n=min(128,T-max(len(a),len(b)))
                pairs.append(([1]+encode(s[-n:]),a,b))
    def pad(seqs):
        length=max(map(len,seqs))
        return torch.tensor([s+[0]*(length-len(s)) for s in seqs],device=args.device)
    m.to(args.device)
    opt=torch.optim.AdamW(m.parameters(),lr=args.lr or (4e-5 if args.base else 3e-4))
    args.out.mkdir(parents=True,exist_ok=False)
    label='FuxiLang'+time.strftime('%y%m%d')+'-'+param_label(sum(p.numel() for p in m.parameters()))
    print(label,'text',len(rows),'soft',len(soft),'pairs',len(pairs),'device',args.device)
    for step in range(1,args.steps+1):
        x=pad(rng.choices(rows,k=args.batch))
        y=x[:,1:]
        opt.zero_grad(set_to_none=True)
        loss=F.cross_entropy(m.head(m(x[:,:-1])[y!=0]),y[y!=0])
        if soft:
            samples=rng.choices(soft,k=args.batch)
            z=pad([s for s,_ in samples])
            last=m(z)[torch.arange(len(z),device=z.device),z.ne(0).sum(1)-1]
            targets=torch.zeros((len(z),len(chars)))
            for i,(_,scores) in enumerate(samples):
                for token,prob in scores.items():targets[i,token]=prob
            loss=loss+.25*F.cross_entropy(m.head(last),F.normalize(targets,p=1).to(z.device))
        if pairs:
            samples=rng.choices(pairs,k=max(1,args.batch//2))
            seqs=[(s,word) for s,a,b in samples for word in (a,b)]
            z=pad([s+word for s,word in seqs])
            mask=pad([[0]*(len(s)-1)+[1]*len(word) for s,word in seqs]).bool()
            lp=-F.cross_entropy(m.head(m(z[:,:-1])[mask]),z[:,1:][mask],reduction='none')
            path=torch.stack([v.mean() for v in lp.split([len(w) for _,w in seqs])])
            loss=loss+.2*F.softplus(.25+path[1::2]-path[::2]).mean()
        loss.backward()
        nn.utils.clip_grad_norm_(m.parameters(),1.,error_if_nonfinite=True)
        opt.step()
        if step==1 or step%50==0:print(step,float(loss.detach()),flush=True)
        if step%args.every==0 or step==args.steps:
            save(m,shape,chars,args.out/(label+('' if step==args.steps else f'-step{step}')+'.fxlm'))
if __name__=='__main__':main()
