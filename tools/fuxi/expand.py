"""Rebuild the supplementary dictionaries from the same public Frost snapshot."""
from pathlib import Path
from collections import Counter
from math import log1p
from itertools import product
import hashlib
import json
import re
import sys
from compile_dicts import rows, entries
from natural import syllable

raw = Path(__file__).resolve().parents[2] / "app/src/main/res/raw"
frost = Path(sys.argv[1])
chars, known, freq = {}, set(), Counter()
for line in (raw/"fuxi_wubi86.tsv").read_text().splitlines():
    key, word, _, weight = line.split("\t")
    known.add(word)
    if len(word)==1 and len(key)==4 and "z" not in key:
        chars[word]=max(chars.get(word,(-100,"")),(float(weight),key))

def spell(word):
    if not all(c in chars for c in word):
        return ""
    first = [chars[c][1] for c in word]
    if len(word)==2: return first[0][:2]+first[1][:2]
    if len(word)==3: return first[0][0]+first[1][0]+first[2][:2]
    return "".join(k[0] for k in first[:3]+first[-1:])

extra = {}
sources=[]
for stem in ("inputmethod","computer","exthot","industry_product","shulihua","geography","place","idiom","sport","history","food","game"):
    src=frost/"cn_dicts_cell"/(stem+".dict.yaml")
    sources.append(src)
    for word,code,count,_ in rows(src.read_text()):
        if not re.fullmatch("[一-鿿]{2,7}",word) or len(code.split())!=len(word): continue
        if not re.fullmatch("[a-z ]+",code): continue
        if count<4 and stem in ("idiom","food","game","history","sport"): continue
        extra[word,code]=max(extra.get((word,code),0),count)
        if word not in known: freq[word]=max(freq[word],count)
for stem in ("base","ext","others"):
    src=frost/"cn_dicts"/(stem+".dict.yaml")
    sources.append(src)
    for word,code,count,_ in rows(src.read_text()):
        if (word,code) in extra: del extra[word,code]
        if word not in known and 2<=len(word)<=7:
            freq[word]=max(freq[word],count)
counts=Counter()
wubi={}
for word,n in freq.most_common():
    key=spell(word)
    if not key or counts[key]>=4: continue
    counts[key]+=1
    wubi[key,word]=-4.8+min(1.75,.17*log1p(n))
    if len(wubi)==50000: break
pinyin,natural={},{}
for (word,code),n in sorted(extra.items(),key=lambda t:(-t[1],t[0]))[:18000]:
    key,kind,score=next(entries("pinyin",word,code,n,src))
    if len(key)>24: continue
    pinyin[key,word]=score-1.6
    for keys in product(*(syllable(s) for s in code.split())):
        natural["".join(keys),word]=score-1.6
def sha(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()

manifest = {
    "frost": {str(src.relative_to(frost)): sha(src) for src in sources},
    "wubi86": sha(raw/"fuxi_wubi86.tsv"),
    "compiled": {},
}
for name,d in (("wubi",wubi),("pinyin",pinyin),("natural",natural)):
    print(name,len(d))
    with (raw/("extra_"+name+".tsv")).open("w") as out:
        for (code,word),score in sorted(d.items()):
            out.write(f"{code}\t{word}\tfull\t{score:.4f}\n")
    compiled=raw/("extra_"+name+".tsv")
    manifest["compiled"][compiled.name]={"entries": len(d), "sha256": sha(compiled)}

Path(__file__).with_name("extra_manifest.json").write_text(json.dumps(manifest,indent=2)+"\n")
