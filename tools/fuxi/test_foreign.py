"""Independent in-memory archive model, using only synthetic Lua as inert text."""
import io
import re
import unittest
import zipfile
from pack import DOC,SOURCE

CODE=(SOURCE/'ForeignThemes.kt').read_text()
ROOT=DOC/'fixtures/rabbit'

def regex(name):
    return re.compile(re.search(r'val '+name+r'=Regex\("""(.*?)"""\)',CODE)[1])

def inspect(files):
    data=io.BytesIO()
    with zipfile.ZipFile(data,'w') as out:
        for path,text in files.items():
            entry=zipfile.ZipInfo()
            entry.filename=path  # Preserve literal backslashes on Windows.
            out.writestr(entry,text)
    with zipfile.ZipFile(data) as archive:
        names=[e.orig_filename for e in archive.infolist()]
        for name in names:
            if any(p in ('','.','..') for p in name.rstrip('/').split('/')) or ':' in name or chr(92) in name:
                raise ValueError(name)
        roots=[n[:-8] for n in names if n.split('/')[-1]=='main.lua' and
               any(x.startswith(n[:-8]) and regex('stylePath').fullmatch(x[len(n)-8:]) for x in names)]
        if len(roots)!=1: raise ValueError('ambiguous')
        root=roots[0]
        def source(name):
            info=archive.getinfo(root+name)
            if info.file_size>524288: raise ValueError('oversize')
            return archive.read(info).decode()
        name=regex('title').fullmatch(source('main.lua').splitlines()[0])[1]
        colors=[m[2][-6:] for line in source('styles/dawn/main.lua').splitlines() if
                (m:=regex('literal').fullmatch(line.strip()))]
        letters=''.join(regex('letter').findall(source('keyboards/qwerty26.lua')))
        return name,colors,letters

class Foreign(unittest.TestCase):
    def setUp(self):
        self.files={p.relative_to(ROOT).as_posix():p.read_text() for p in ROOT.rglob('*.lua')}

    def test_archive(self):
        for prefix in ('','themes/测试/'):
            files={prefix+k:v for k,v in self.files.items()}
            files[prefix+'main.lua']+='ai_config = { api_key="DO_NOT_COPY" }\n'
            files[prefix+'asr_config.lua']='DO_NOT_COPY'
            name,colors,letters=inspect(files)
            self.assertEqual((name,colors[0],letters),('晨光','F3E4D7','qwertyuiopasdfghjklzxcvbnm'))
            self.assertNotIn('DO_NOT_COPY',str((name,colors,letters)))
            self.assertFalse(regex('literal').fullmatch("background = load('dynamic')"))

    def test_reject(self):
        for path in ['../main.lua','a//b','/main.lua','C:/main.lua','a/./b','a'+chr(92)+'b']:
            with self.assertRaises(ValueError):inspect({**self.files,path:'x'})
        with self.assertRaises(ValueError):inspect({**self.files,'main.lua':'X'*524289})
        with self.assertRaises(ValueError):inspect({**self.files,**{'other/'+k:v for k,v in self.files.items()}})
        self.assertIsNone(regex('letter').match('{click = get_keyboard()}'))
        self.assertEqual(regex('digit').findall('{click="2",label="2 ABC"}'),[('2','2','ABC')])

    def test_source(self):
        for fragment in ('CRC32()', 'it.startsWith(root)', 'remaining-=bytes.size', 'startsWith("ai_config")',
                         'startsWith("asr_config")','File(stage,"pack.json")','roots.singleOrNull()'):
            self.assertIn(fragment,CODE)
        for forbidden in ['Runtime.', 'WebView', 'evaluate','copyTo(', 'File(stage,path','java.net','loadLibrary']:
            self.assertNotIn(forbidden,CODE)
        install=(SOURCE/'ResourcePacks.kt').read_text().split('fun install(')[1].split('fun parse(')[0]
        self.assertIn('if(!binary &&',install)
        self.assertIn('require(expected<=12)',install)
        self.assertIn('ForeignThemes.convert(z,stage)',install)

if __name__=='__main__':unittest.main()
