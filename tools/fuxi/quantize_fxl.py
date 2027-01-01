"""Pack FuxiLang weights as little-endian blocks of one FP32 scale and 192 signed bytes."""
import argparse,struct
from pathlib import Path
import numpy as np
def pack(src,dst):
 raw=src.read_bytes()
 magic,v,d,t,l=struct.unpack_from('<4s4I',raw)
 ratios={b'FXL1':[3]*6,b'FXW1':[5]*6,b'FXA1':[6]*8,b'FXB1':[7]*10,b'FXC1':[8,9]*5}.get(magic,[])
 if not ratios or d!=192 or t not in (32,144) or l!=len(ratios) or not 64<=v<=16384:raise ValueError("unsupported FXL1")
 off=20+2*v
 x=np.frombuffer(raw,offset=off,dtype='<f4').reshape(-1,d)
 if x.shape[0]!=2*v+t+sum((4+2*f)*d+4 for f in ratios)+2 or not np.isfinite(x).all() or abs(x).max()>128:raise ValueError("invalid weights")
 z=np.empty(x.shape[0],dtype=[('scale','<f4'),('q','i1',(d,))])
 z['scale']=np.max(abs(x),axis=1)/127
 z['q']=np.rint(x/np.where(z['scale']>0,z['scale'],1)[:,None]).clip(-127,127)
 err=np.sqrt(np.mean((x-z['q']*z['scale'][:,None])**2))
 data=(b'FXI8' if magic==b'FXL1' else magic[:3]+b'8')+raw[4:off]+z.tobytes()
 with dst.open('xb') as f:f.write(data)
 print(len(raw),len(data),'rms',float(err))
if __name__=='__main__':
 cli=argparse.ArgumentParser(description=__doc__)
 cli.add_argument('source',type=Path);cli.add_argument('output',type=Path)
 a=cli.parse_args();pack(a.source,a.output)
