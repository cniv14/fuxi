"""Run the actual phone and Windows profile-select queries against synthetic rows."""
import re
import sqlite3
from pathlib import Path

root = Path(__file__).resolve().parents[2]
app = root / 'app/src/main/java/cn/fuxi/input/fuxi'
control = root / 'desktop/windows/control/Sync.cs'


def source(path, expression):
    matches = re.findall(expression, path.read_text(encoding='utf-8'), re.S)
    assert len(matches) == 1, expression
    return matches[0]


def profile(tables):
    db = sqlite3.connect(':memory:')
    for table in tables:
        db.execute(table)
    return db


phone = profile([source(app/'Profile.kt', r'"(CREATE TABLE IF NOT EXISTS priorities[^"]+)"'),
                 source(app/'Profile.kt', r'onCreate.*?"(CREATE TABLE words[^"]+)"')])
win = profile([source(control, r'"(CREATE TABLE IF NOT EXISTS '+name+r'\([^"]+)"')
               for name in ('choices', 'phrases', 'priorities')])
android_query = source(app/'ProfileSync.kt', r'rawQuery\("""(SELECT scheme,code,word,.*?GROUP BY scheme,code,word)"""')
desktop_query = source(control, r'@"(SELECT scheme,code,text,.*?GROUP BY scheme,code,text)"')
for encoder,code,term,n,custom,level in [
    ('pinyin', 'fuxi', '伏羲', 4, 1, 100),
    ('wubi86', 'wq', '你', 3, 0, -2),
    ('english', 'hello', 'Hello', 8, 0, 1),
    ('pinyin', 'ni', '你', 0, 0, 2),
    ('natural', 'nihk', '你好', 5, 0, 9),
    ('import/local', 'test', '导入词条', 1, 0, 1),
    ('raw', 'raw', '隐私原文', 3, 0, 1)
]:
    key=encoder,code,term
    if n:
        if encoder=='english':
            for i in (1,4):
                phone.execute('INSERT INTO words VALUES (?,?,?,?,?,?)',(f'english-{i}',code,term,encoder,0,n//2))
        else:
            phone.execute('INSERT INTO words VALUES (?,?,?,?,?,?)',(encoder,code,term,encoder,custom,n))
        win.execute('INSERT INTO choices VALUES (?,?,?,?)', (*key,n-custom))
        if custom:
            win.execute('INSERT INTO phrases VALUES (?,?,?,?,?)', (*key,'',1))
    for db in (phone,win):
        db.execute('INSERT INTO priorities VALUES (?,?,?,?)',(*key,level))
phone.execute("INSERT INTO words VALUES ('legacy','test','旧词','pinyin',2,10)")
a=phone.execute(android_query).fetchall()
b=win.execute(desktop_query).fetchall()
assert a==b and len(a)==4, (a,b)
assert ('pinyin','fuxi','伏羲',4,1,100) in a
assert ('pinyin','ni','你',0,0,2) in a
assert ('english','hello','Hello',8,0,1) in a
print("Android and Windows profile queries OK: counts, custom phrases, priorities and exclusions")
