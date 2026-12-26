"""Bundle distilled weights and quantized teacher backoff probabilities (public prompts only)."""
import sys,struct,json,math,ctypes,collections
from pathlib import Path
if sys.platform=='win32':
 def simplify(s):
    b=ctypes.create_unicode_buffer(len(s)+1)
    return b.value if ctypes.windll.kernel32.LCMapStringW(0x804,0x02000000,s,len(s),b,len(b)) else s
else:
 from opencc import OpenCC
 simplify=OpenCC('t2s').convert
root=Path(sys.argv[1])
table=collections.defaultdict(collections.Counter)
for line in (root/'q4.jsonl').read_text(encoding='utf8').splitlines():
    s,options=json.loads(line)
    if len(s)<3 or not options:continue
    key=simplify(s[-10:])
    for w,p in options[:14]:
        if p>=.001:table[key][simplify(w)]+=p
def string(t):
    b=t.encode()
    return bytes([len(b)])+b
for suffix,params,name in [('',515598,'fuxi_next'),('L',879242,'fuxi_next_large')]:
    model=bytearray((root/f'FuxiNext-33{suffix}.bin').read_bytes())
    vocab,depth=struct.unpack_from('<II',model,4)
    assert vocab*129+16*64+depth*33472==params
    records=bytearray()
    count=0
    for key,values in sorted(table.items()):
        if len(values)<3:continue
        options=values.most_common(12)
        if options[0][1]<.035:continue
        count+=1
        records+=string(key)+bytes([len(options)])
        for w,p in options:records+=string(w)+bytes([min(255,round(-16*math.log(p/options[0][1])))])
    model+=struct.pack('<4sI',b'FXQ1',count)+records
    (root/f'fxp-261226.1-{params}.bin').write_bytes(model)
    Path(f'app/src/main/res/raw/{name}.bin').write_bytes(model)
    print(name,params,count,len(model))
