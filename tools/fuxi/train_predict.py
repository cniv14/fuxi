"""Train the optional on-device continuation transformer from a public Chinese TSV."""
import bz2, collections, ctypes, math, random, re, struct, sys
from pathlib import Path
import numpy as np
import torch
from torch import nn

torch.manual_seed(37)
torch.set_num_threads(6)
rng=random.Random(37)
def simplified():
    if sys.platform!='win32':
        from opencc import OpenCC
        return OpenCC('t2s').convert
    def convert(s):
        dest=ctypes.create_unicode_buffer(len(s)+1)
        if ctypes.windll.kernel32.LCMapStringW(0x804,0x02000000,s,len(s),dest,len(dest)):
            return dest.value
        return s
    return convert

convert=simplified()
with bz2.open(sys.argv[1],'rt',encoding='utf8') as stream:
    rows=list(dict.fromkeys(w for line in stream for w in re.findall('[一-鿿]{3,}',convert(line.rstrip().split('\t')[-1]))))
rng.shuffle(rows)
train,test=rows[2500:],rows[:2500]
vocab=['_']+[c for c,n in collections.Counter(''.join(train)).most_common(2499)]
index={t:i for i,t in enumerate(vocab)}
N,D,H=10,64,4
def dataset(rows,cap):
    data=[]
    for s in rows:
        ids=[0]*N+[index.get(c,0) for c in s]
        for i in rng.sample(range(N+1,len(ids)),min(cap,len(s)-1)):
            if ids[i] and ids[i-1]:data.append(ids[i-N:i+1])
    return torch.tensor(data)
tr=dataset(train,3);te=dataset(test,3)
print('train/test',len(tr),len(te),flush=True)
class Block(nn.Module):
    def __init__(self):
        super().__init__()
        self.qkv=nn.Linear(D,3*D)
        self.proj=nn.Linear(D,D)
        self.norm=nn.LayerNorm(D)
        self.up=nn.Linear(D,2*D)
        self.down=nn.Linear(2*D,D)
        self.end=nn.LayerNorm(D)
    def forward(self,x):
        q,k,v=self.qkv(x).reshape(-1,N,3,H,D//H).permute(2,0,3,1,4)
        z=nn.functional.scaled_dot_product_attention(q,k,v,is_causal=True)
        x=self.norm(x+self.proj(z.transpose(1,2).reshape(-1,N,D)))
        return self.end(x+self.down(torch.relu(self.up(x))))
class Next(nn.Module):
    def __init__(self):
        super().__init__()
        self.word=nn.Embedding(len(vocab),D)
        self.pos=nn.Embedding(N,D)
        self.blocks=nn.Sequential(Block(),Block())
        self.out=nn.Linear(D,len(vocab))
    def forward(self,t):
        return self.out(self.blocks(self.word(t)+self.pos(torch.arange(N)))[ :,-1])
model=Next()
opt=torch.optim.AdamW(model.parameters(),lr=.003)
loss=nn.CrossEntropyLoss()
best=0
for epoch in range(7):
    if epoch==5:opt.param_groups[0]['lr']=.001
    for batch in tr[torch.randperm(len(tr))].split(512):
        opt.zero_grad()
        l=loss(model(batch[:,:N]),batch[:,N])
        l.backward()
        opt.step()
    with torch.no_grad():
        pred=torch.cat([model(b[:,:N]).topk(5).indices for b in te.split(512)])
        hits=(pred==te[:,N,None]).float().mean(0).cumsum(0)
        print(epoch,hits.tolist(),flush=True)
        if hits[-1]<=best:continue
        best=hits[-1].item()
        with open(sys.argv[2],'wb') as f:
            f.write(b'FXT1'+struct.pack('<I',len(vocab))+''.join(vocab).encode('utf-16le'))
            for p in model.parameters():f.write(p.detach().numpy().astype('<f4').tobytes())
        print('parity',te[0,:N].tolist(),pred[0].tolist(),flush=True)
