"""Chronological reranker experiment. Private outputs include user phrase counts."""
import sys,struct,collections
from pathlib import Path
from personal_rank import read,dataset,features,fit,save,learn
import torch,numpy as np
from torch import nn
torch.set_num_threads(4)
rows=read(sys.argv[1])
folder=Path(sys.argv[2])
base=Path('app/src/main/res/raw/fuxi_student.bin')
width=12+6*(base.read_bytes()[3]-48)
pcount=width*2*32+64+20
def testset(rows,table):
    x=[];y=[]
    for r in rows:
        opts=r['candidates'][:24]
        j=next((i for i,c in enumerate(opts) if c['text']==r['committed']),-1)
        if j<0 or len(opts)<2 or len(r['parts'])!=1:continue
        x.append([features(table,r['input'],c,i) for i,c in enumerate(opts)])
        y.append(j)
    z=np.zeros((len(x),24,20))
    for i,a in enumerate(x):z[i,:len(a)]=a
    return z,np.array(y),np.arange(24)[None,:]>=np.array(list(map(len,x)))[:,None]
def report(name,scores,y,mask):
    scores[mask]=-1e9
    rank=(scores.argsort(1)[:,::-1]==y[:,None]).argmax(1)+1
    print(name,len(y),[round(float((rank<=k).mean()*100),3) for k in (1,3,5,8)],'MRR',round(float((1/rank).mean()),6),flush=True)
def train(data,n,epochs):
    x,y,mask,table=dataset(data)
    w=fit(x,y,mask)
    test=testset(rows[n:],table) if n<len(rows) else None
    if test:
        tx,ty,tm=test
        report('baseline',tx@w,ty,tm)
    else:
        save(folder/f'fxr-261226.1-{pcount}.bin',base,w,table)
    for h in (16,64):
        torch.manual_seed(241)
        net=nn.Sequential(nn.Linear(20,h),nn.Tanh(),nn.Linear(h,1,bias=False))
        opt=torch.optim.AdamW(net.parameters(),lr=.008,weight_decay=.04)
        X=torch.tensor(x,dtype=torch.float32)
        W=torch.tensor(w,dtype=torch.float32)
        M=torch.tensor(mask)
        Y=torch.tensor(y)
        for epoch in range(epochs):
            if epoch==8:opt.param_groups[0]['lr']=.002
            for ix in torch.randperm(len(y)).split(192):
                a=X[ix]
                score=a@W+net(a).squeeze(-1)
                loss=nn.functional.cross_entropy(score.masked_fill(M[ix],-1e8),Y[ix])
                opt.zero_grad();loss.backward();opt.step()
            if test and epoch in (3,7,11):
                with torch.no_grad():
                    res=net(torch.tensor(tx,dtype=torch.float32)).squeeze(-1).numpy()
                report((h,epoch),tx@w+res,ty,tm)
        if not test:
            file=folder/f'fxr-261226.1-{pcount+22*h}.bin'
            save(file,base,w,table)
            with file.open('ab') as f:
                f.write(struct.pack('<4sI',b'FXH1',h))
                for p in net.parameters():f.write(p.detach().numpy().astype('<f4').tobytes())
            print(file,len(table))
split=int(len(rows)*.8)
train(rows[:split],split,12)
train(rows,len(rows),8)
