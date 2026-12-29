"""Use: python3 iris-model.py own.moc3 texture.png output.zip (local, no overwrite)."""
import base64, json, struct, sys, zipfile
from pathlib import Path

def encode(path):
    with Path(path).open('rb') as f:
        data=f.read(32769)
    if len(data)>32768:
        raise ValueError('input exceeds the inline media budget')
    return data,base64.b64encode(data).decode('ascii')

def pack(model,texture,destination):
    model,m=encode(model)
    texture,t=encode(texture)
    if not model.startswith(b'MOC3\x01\x00') or len(model)<704:
        raise ValueError('expected little-endian MOC3 v1')
    if not texture.startswith(b'\x89PNG\r\n\x1a\n\x00\x00\x00\rIHDR') or len(texture)<33 or not all(
        0<n<=1024 for n in struct.unpack_from('>II',texture,16)):
        raise ValueError('expected PNG up to 1024 x 1024')
    src=Path(__file__).parent/'examples/irisdeck'
    page=(src/'panel2.html').read_text(encoding='utf8')
    page=page.removesuffix('</script>')+f'PolarUI.model("{m}","{t}");\nPolarUI.motion(0.8,1200);\n</script>'
    if len(page.encode())>32768:
        raise ValueError('panel2.html exceeds 32 KiB; use a smaller mesh or texture')
    manifest=json.loads((src/'pack.json').read_bytes())
    manifest['id']='irisactor'
    with zipfile.ZipFile(destination,'x') as z:
        z.writestr(zipfile.ZipInfo('pack.json'),json.dumps(manifest,ensure_ascii=False).encode())
        z.writestr(zipfile.ZipInfo('panel2.html'),page.encode())

if __name__=='__main__':
    if len(sys.argv)!=4:sys.exit(__doc__)
    pack(*sys.argv[1:])
