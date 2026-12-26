"""Build a public FXP1 table from Tatoeba Chinese sentences and aggregate coefficients only."""
import bz2, collections, ctypes, math, re, struct, sys
from pathlib import Path

# Shared coefficients. No user vocabulary, code pairs or logs.
weights=(1.10245,.37561,-1.25822,1.46260,-.18605,.01372,-.01102,-.32443,-.28283,-1.28767,-3.21394,-2.37193,1.06351,-.05971,-2.26065,-.18893,.63932,-.65375,-.00013,0.)
def simplify(s):
    buf=ctypes.create_unicode_buffer(len(s)+1)
    if ctypes.windll.kernel32.LCMapStringW(0x804,0x02000000,s,len(s),buf,len(buf)):
        return buf.value
    return s
if sys.platform!='win32':
    from opencc import OpenCC
    simplify=OpenCC('t2s').convert
counts=collections.Counter()
with bz2.open(sys.argv[1],'rt',encoding='utf8') as src:
    for line in src:
        for text in re.findall('[一-鿿]+',simplify(line.rstrip().split('\t')[-1])):
            for n in range(1,5):
                counts.update(text[i:i+n] for i in range(len(text)-n+1))
# Compress high counts to limit the influence of common particles.
grams=[(s,max(1,round(math.sqrt(n)))) for s,n in counts.most_common(80000) if n>=3]
with Path(sys.argv[2]).open('wb') as out:
    out.write(struct.pack('<4s20fI',b'FXP1',*weights,len(grams)))
    for s,n in grams:
        b=('g'+s).encode()
        out.write(struct.pack('<H',len(b))+b+struct.pack('<I',n))
print(len(grams))
