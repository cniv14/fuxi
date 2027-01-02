"""Use a local llama.cpp server as a raw completion teacher."""
import argparse,json,math,random,os,urllib.request
from pathlib import Path

def parse(doc):
    entries=doc.get("completion_probabilities") or []
    if not entries:raise ValueError("No completion probabilities. Check llama-server n_probs support.")
    pairs=entries[0].get("top_logprobs") or entries[0].get("probs") or []
    out=[]
    for x in pairs:
        word=x.get("token") or x.get("tok_str")
        p=x.get("prob",x.get("p"))
        if p is None:p=math.exp(x.get("logprob",-999))
        if isinstance(word,str) and word and 0<p<=1 and "\ufffd" not in word:
            out.append([word,p])
    return out

def main():
    cli=argparse.ArgumentParser()
    cli.add_argument("--text",type=Path,required=True)
    cli.add_argument("--out",type=Path,required=True)
    cli.add_argument("--port",type=int,default=18357)
    cli.add_argument("--limit",type=int,default=5000)
    args=cli.parse_args()
    rng=random.Random(92)
    done=set()
    if args.out.exists():
        with args.out.open(encoding="utf-8") as f:
            done={json.loads(l)[0] for l in f}
    client=urllib.request.build_opener(urllib.request.ProxyHandler({}))
    headers={"Content-Type":"application/json"}
    if os.getenv("LLAMA_API_KEY"):headers["Authorization"]="Bearer "+os.environ["LLAMA_API_KEY"]
    count=0
    with args.text.open(encoding="utf-8-sig") as src,args.out.open("a",encoding="utf-8") as out:
        for line in src:
            line=line.strip()
            if len(line)<2:continue
            end=rng.randrange(1,len(line))
            s=line[max(0,end-128):end]
            if s in done:continue
            body=json.dumps(dict(prompt=s,n_predict=1,n_probs=64,temperature=1.0,
                top_k=0,top_p=1.0,cache_prompt=False,stream=False)).encode()
            req=urllib.request.Request(f"http://127.0.0.1:{args.port}/completion",body,headers)
            with client.open(req,timeout=180) as res:
                pairs=parse(json.load(res))
            if not pairs:continue
            out.write(json.dumps([s,pairs],ensure_ascii=False)+"\n")
            out.flush()
            done.add(s)
            count+=1
            if count%100==0:print(count,flush=True)
            if count>=args.limit:break
    print("New teacher rows",count)
if __name__=="__main__":main()
