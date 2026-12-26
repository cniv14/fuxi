"""Fine-tune FuxiNext from a FXT1 checkpoint with local Qwen soft labels."""
import json
from pathlib import Path
import numpy as np
import torch,struct,bz2,ctypes,collections,random,sys,re
from torch import nn
torch.set_num_threads(6)
torch.manual_seed(133)
rng=random.Random(37)
corpus,seed,labels,target=sys.argv[1:5]
large="--large" in sys.argv
depth=4 if large else 2

def simplify(s):
    b=ctypes.create_unicode_buffer(len(s)+1)
    if ctypes.windll.kernel32.LCMapStringW(0x804,0x02000000,s,len(s),b,len(b)):return b.value
    return s
if sys.platform!='win32':
    from opencc import OpenCC
    simplify=OpenCC('t2s').convert
with bz2.open(corpus,'rt',encoding='utf8') as f:
    sentences=list(dict.fromkeys(s for line in f for s in re.findall('[一-鿿]{3,}[，。？！]?',simplify(line.rstrip().split('\t')[-1]))))
rng.shuffle(sentences)
valid=sentences[:2400]
sentences=sentences[2400:]
teachers={simplify(s):[(simplify(w),p) for w,p in a] for s,a in map(json.loads,open(labels,encoding='utf8')) if a}
facts="""世界最高峰 世界上最高的山峰 地球上最高的山 世界上最高的山 世界第一高峰 全球最高峰 珠穆朗玛峰
世界上最大的海洋 世界第一大洋 太平洋
世界上最大的国家 俄罗斯
世界上最大的岛屿 格陵兰岛
世界上最高的高原 青藏高原
中国最长的河流 我国最长的河流 长江
中国首都 中国的首都 中华人民共和国的首都 我国的首都 北京
法国的首都 巴黎
英国的首都 伦敦
美国的首都 华盛顿
俄罗斯的首都 莫斯科
日本的首都 东京
德国的首都 柏林
意大利的首都 罗马
加拿大的首都 渥太华
澳大利亚的首都 堪培拉
江苏的省会 南京
四川的省会 成都
浙江省的省会 杭州
湖北的省会 武汉
广东省的省会 广州
地球的卫星 地球唯一的天然卫星 月球
太阳系最大的行星 木星
离太阳最近的行星 水星
离地球最近的恒星 太阳
水的化学式 H2O
二氧化碳的化学式 CO2
中国的国宝 大熊猫
红楼梦的作者 曹雪芹
西游记的作者 吴承恩
三国演义的作者 罗贯中
水浒传的作者 施耐庵
静夜思的作者 李白
世界上最大的动物 蓝鲸"""
qa={}
for line in facts.splitlines():
    *names,word=line.split()
    for s in names:qa[s+'是']=word
base=Path(seed).read_bytes()
assert base[:4]==b'FXT1'
v=struct.unpack_from('<I',base,4)[0]
vocab=list(base[8:8+v*2].decode('utf-16-le'))
vocab+=list(dict.fromkeys(c for c in '，。？！、：；'+''.join(qa)+''.join(qa.values()) if c not in vocab))
vocab+=list(dict.fromkeys(t[i:] for t in qa.values() for i in range(len(t)) if t[i:] not in vocab))
freq=collections.Counter()
for s,items in teachers.items():
    for w,p in items[:18]:freq[w]+=p**.6
seen=set(vocab)
vocab.extend([w for w,n in freq.most_common() if w not in seen][:(3200 if large else 900)])
idx={w:i for i,w in enumerate(vocab)}
N,D,H=16,64,4
def ids(s):return [idx.get(c,0) for c in s]
def context(s,r=''):return ids(r[:6].ljust(6,'_')[::-1]+s[-10:].rjust(10,'_'))
def corpus_set(lines,cap):
    result=[]
    for s in lines:
        for i in rng.sample(range(1,len(s)),min(len(s)-1,cap)):
            if s[i] in idx:
                result.append(context(s[:i],s[i+1:] if rng.random()<.33 else '')+[idx[s[i]]])
    return torch.tensor(result)
tr=corpus_set(sentences,1)
te=corpus_set(valid,2)
examples=[]
for s,a in teachers.items():
    scores=collections.Counter()
    for w,p in a[:32]:
        if w in idx:scores[w]+=p**.75
        if len(w)>1 and w[0] in idx:scores[w[0]]+=.3*p**.75
    if s in qa:
        for w,x in [(qa[s],1.2),(qa[s][0],1.),('哪',.46),('？',.49),('什么',.23)]:
            if w in idx:scores[w]+=x
    if scores:examples.append((s,scores))
for s,w in qa.items():
    for i in range(len(w)):
        a=collections.Counter({w[i:]:1.,w[i]:.8})
        if not i:a.update({'哪':.34,'？':.38,'什么':.18})
        examples.extend([(s+w[:i],a)]*4)
        examples.append((rng.choice(['你知道','请问','我想知道','其实','答案是','听说'])+s+w[:i],a))
    for part in ('是什么','是哪里','是哪一个'):
        examples.append((s[:-1]+part,collections.Counter({'？':1.,w:.32})))
X=torch.tensor([context(s) for s,a in examples])
Y=torch.zeros(len(examples),len(vocab))
for i,(_,a) in enumerate(examples):
    for w,p in a.items():
        if w in idx:Y[i,idx[w]]=p
Y/=Y.sum(1,keepdim=True).clamp_min(.001)
print('vocab, train, test, teacher',len(vocab),len(tr),len(te),len(teachers),flush=True)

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
        self.blocks=nn.Sequential(*(Block() for _ in range(depth)))
        self.out=nn.Linear(D,len(vocab))
    def forward(self,t):
        return self.out(self.blocks(self.word(t)+self.pos(torch.arange(N)))[ :,-1])
model=Next()
with torch.no_grad():
    src=np.frombuffer(base,dtype='<f4',offset=8+2*v).copy()
    off=0
    for name,p in model.named_parameters():
        if name.startswith(('blocks.2.','blocks.3.')):
            if 'proj.' in name or 'down.' in name:p.zero_()
            continue
        view=p[:v] if name in ('word.weight','out.weight','out.bias') else p[6:] if name=='pos.weight' else p
        if name=='out.bias':p.fill_(-3.)
        if name=='pos.weight':p[:6].zero_()
        view.copy_(torch.from_numpy(src[off:off+view.numel()]).view_as(view))
        off+=view.numel()
    assert off==len(src)
opt=torch.optim.AdamW(model.parameters(),lr=.0013)
params=sum(p.numel() for p in model.parameters())
print("parameters",params,flush=True)
def save():
    with open(target,'wb') as f:
        f.write(b'FXT2'+struct.pack('<II',len(vocab),depth))
        for t in vocab:
            b=t.encode();f.write(bytes([len(b)])+b)
        for p in model.parameters():f.write(p.detach().numpy().astype('<f4').tobytes())
best=-1
for epoch in range(5):
    if epoch==4:opt.param_groups[0]['lr']=.00045
    for b in tr[torch.randperm(len(tr))].split(512):
        z=torch.randint(len(X),(80,))
        opt.zero_grad()
        scores=model(torch.cat([b[:,:N],X[z]]))
        loss=nn.functional.cross_entropy(scores[:len(b)],b[:,N])+.23*nn.functional.cross_entropy(scores[len(b):],Y[z])
        loss.backward();opt.step()
    with torch.no_grad():
        pred=torch.cat([model(b[:,:N]).topk(8).indices for b in te.split(512)])
        print(epoch,'top1,8',((pred==te[:,N,None]).float().mean(0).cumsum(0)[[0,7]]).tolist(),flush=True)
        for s in ['世界最高峰是','中国的首都是','今天晚上','我喜欢','比起']:
            print(s,[vocab[i] for i in model(torch.tensor([context(s)])).topk(8).indices[0]],flush=True)
        hit=(pred==te[:,N,None]).float().mean(0).cumsum(0)
        quality=float(hit[0]+hit[-1])
        if epoch>=1 and quality>best:
            best=quality
            print("saving epoch",epoch+1)
            save()
