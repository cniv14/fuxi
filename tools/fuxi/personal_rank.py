"""Train a private candidate reranker from local Fuxi JSONL. Never publish outputs."""
import argparse, collections, json, math, struct
from pathlib import Path
import numpy as np
from scipy.optimize import minimize
from scipy.special import softmax

def read(path):
    with open(path,encoding='utf-8-sig') as stream:
        rows=sorted(map(json.loads,stream),key=lambda r:r['time_ms'])
    return [r for r in rows if r['source']=='conversion' and r['candidates'] and r['committed'] and r['input']]

def keys(code,text):
    return ('c'+code,'w'+text,'p'+code+'\t'+text)

def learn(table,row):
    text=row['committed']
    if len(text)>64 or len(row['input'])>64:return
    table.update(keys(row['input'],text))
    for s in row['parts']:
        if len(row['parts'])>1:table.update(keys(s['code'],s['text']))
    for n in range(1,min(5,len(text))+1):
        table.update('g'+text[i:i+n] for i in range(len(text)-n+1))

def features(table,code,c,i):
    text=c['text']
    a,b,p=[table[k] for k in keys(code,text)]
    gram=[sum(math.log1p(table['g'+text[j:j+n]]) for j in range(len(text)-n+1))/max(1,len(text)-n+1) for n in range(1,6)]
    return [i==0,i==1,math.log1p(i),math.log1p(p),math.log1p(b),p/max(1,a),p>0,
            p>1,p==0 and a>2,len(text),c['code']!=code,len(c['code'])!=len(code),
            c['scheme']=='wubi86',c['scheme']=='english',c['scheme']=='path',*gram]

def dataset(rows):
    counts=collections.Counter()
    X=[];labels=[];length=[]
    for r in rows:
        options=r['candidates'][:24]
        j=next((i for i,c in enumerate(options) if c['text']==r['committed']),-1)
        if j>=0 and len(options)>1 and len(r['parts'])==1:
            X.append([features(counts,r['input'],c,i) for i,c in enumerate(options)])
            labels.append(j)
            length.append(len(options))
        learn(counts,r)
    x=np.zeros((len(X),24,20))
    for i,g in enumerate(X):x[i,:len(g)]=g
    return x,np.array(labels),np.arange(24)[None,:]>=np.array(length)[:,None],counts

def fit(x,y,mask):
    def objective(w):
        z=x@w
        z[mask]=-1e8
        p=softmax(z,axis=1)
        take=(np.arange(len(y)),y)
        loss=-np.log(np.maximum(1e-90,p[take])).sum()+1.5*w@w
        p[take]-=1
        return loss,np.einsum('ij,ijk->k',p,x)+3*w
    return minimize(objective,np.zeros(20),jac=True,method='L-BFGS-B').x

def save(out,base,w,counts):
    with open(out,'wb') as f:
        f.write(Path(base).read_bytes())
        f.write(struct.pack('<4s20fI',b'FXP1',*w,len(counts)))
        for key,n in sorted(counts.items()):
            b=key.encode()
            f.write(struct.pack('<H',len(b))+b+struct.pack('<I',n))

if __name__=='__main__':
    ap=argparse.ArgumentParser()
    ap.add_argument('input')
    ap.add_argument('output')
    ap.add_argument('--base',default='app/src/main/res/raw/fuxi_student.bin')
    args=ap.parse_args()
    rows=read(args.input)
    n=int(len(rows)*.8)
    train=dataset(rows[:n])
    w=fit(*train[:3])
    table=train[3]
    test=[]
    for r in rows[n:]:
        opts=r['candidates'][:24]
        j=next((i for i,c in enumerate(opts) if c['text']==r['committed']),-1)
        if j<0 or len(opts)<2 or len(r['parts'])!=1:continue
        scores=np.array([features(table,r['input'],c,i) for i,c in enumerate(opts)])@w
        order=np.argsort(-scores)
        test.append([j==0,order[0]==j,j<3,j in order[:3],j<5,j in order[:5]])
    print('rows, train, frozen test',len(rows),len(train[1]),len(test))
    print('baseline vs personal top1/3/5',np.mean(test,axis=0))
    x,y,m,counts=dataset(rows)
    w=fit(x,y,m)
    print('examples,keys',len(y),len(counts))
    save(args.output,args.base,w,counts)
