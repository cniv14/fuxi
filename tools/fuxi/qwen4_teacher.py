"""Collect raw next-token distributions from a loopback-only Qwen 3.5 4B instance."""
import secrets
key=secrets.token_hex(20)
import subprocess,sys,json,time,re,urllib.request,concurrent.futures as cf,random,bz2
from pathlib import Path
folder,gguf,seed,corpus,out=map(Path,sys.argv[1:])
url='http://127.0.0.1:18357'
def sample(s):
    body=json.dumps(dict(prompt=s,n_predict=1,n_probs=60,temperature=0.0,cache_prompt=False,return_tokens=True,top_k=0,top_p=1.0)).encode()
    req=urllib.request.Request(url+'/completion',body,{'Content-Type':'application/json','Authorization':'Bearer '+key})
    with urllib.request.urlopen(req,timeout=120) as res:
        data=(json.load(res).get('completion_probabilities') or [{}])[0]
    pairs=data.get('top_logprobs',data.get('probs'))
    if not pairs:return s,[]
    import math
    if s=="世界最高峰是":print(pairs[:2],flush=True)
    a=[(w.get('token',w.get('tok_str','')),round(w.get('prob',w.get('p',math.exp(w.get('logprob',-999)))),7)) for w in pairs]
    return s,[(w,p) for w,p in a if p>0 and re.fullmatch('[一-鿿，。？！、：；a-zA-Z0-9]{1,8}',w)]
prompts=[json.loads(x)[0] for x in seed.open(encoding='utf8')]
rng=random.Random(412)
with bz2.open(corpus,'rt',encoding='utf8') as src:
    rows=[s for line in src for s in re.findall('[一-鿿]{5,}',line.rstrip().split('\t')[-1])]
prompts+= [s[:rng.randint(2,min(len(s)-1,14))] for s in rng.sample(rows,3800)]
prompts=list(dict.fromkeys(prompts))
done=set(json.loads(x)[0] for x in out.open(encoding='utf8')) if out.exists() else set()
prompts=[s for s in prompts if s not in done]
with open(out.with_suffix('.server.log'),'w') as log:
 proc=subprocess.Popen([str(folder/'llama-server.exe'),'-m',str(gguf),'--offline','--host','127.0.0.1','--port','18357','-ngl','99','-np','8','-c','4096','--no-mmproj','--no-webui','--api-key',key],stdout=log,stderr=log,creationflags=getattr(subprocess,'CREATE_NO_WINDOW',0))
 try:
    for i in range(90):
        if proc.poll()!=None:raise RuntimeError('server failed')
        try:
            if urllib.request.urlopen(url+'/health',timeout=2).status==200:break
        except Exception:time.sleep(1)
    probe=sample('世界最高峰是')
    print(probe[1][:8],flush=True)
    assert len(probe[1])>=3
    with cf.ThreadPoolExecutor(8) as pool,out.open('a',encoding='utf8') as f:
        for i,row in enumerate(pool.map(sample,prompts)):
            f.write(json.dumps(row,ensure_ascii=False)+'\n')
            if i%128==0:print(i,len(prompts),flush=True);f.flush()
 finally:
    proc.terminate();proc.wait()
