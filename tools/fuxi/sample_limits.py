"""Exercise the Android v3 -> v4 migration, triggers and trim SQL on SQLite."""
import re
import sqlite3
from pathlib import Path

source = (Path(__file__).resolve().parents[2] /
          'app/src/main/java/cn/fuxi/input/fuxi/Profile.kt').read_text()
migration = source.split('private fun createSampleLimits')[1].split('fun setSampleLimit')[0]
db = sqlite3.connect(':memory:')
db.execute(re.search(r'"(CREATE TABLE samples[^"]+)"', source)[1])
db.executemany("INSERT INTO samples VALUES('trials',?)", ((i,) for i in range(9503)))
for trigger, statement in re.findall(r'db.execSQL\((?:"""(.*?)"""|"([^"]+)")\)', migration, re.S):
    db.execute(trigger or statement)


def check(kind, size, first, last):
    assert db.execute('SELECT n FROM sample_limits WHERE kind=?', (kind,)).fetchone() == (size,)
    rows = db.execute('SELECT line FROM samples WHERE kind=? ORDER BY rowid', (kind,)).fetchall()
    assert len(rows) == size
    if rows:
        assert (rows[0][0], rows[-1][0]) == (str(first), str(last))


check('trials', 9503, 0, 9502)
db.executemany("INSERT INTO samples VALUES('typing',?)", ((i,) for i in range(50004)))
check('typing', 50000, 4, 50003)
db.execute("INSERT INTO samples VALUES('sentences','42')")
db.execute(re.search(r'"(UPDATE sample_limits SET cap=[^"]+)"', source)[1], (2, 'trials'))
db.execute(re.search(r'"(DELETE FROM samples WHERE kind=[^"]+)"', source)[1], ('trials', 'trials', 2))
check('trials', 2, 9501, 9502)
db.execute("INSERT INTO samples VALUES('trials','9503')")
check('trials', 2, 9502, 9503)
db.execute("DELETE FROM samples WHERE kind='typing'")
check('typing', 0, None, None)
check('sentences', 1, 42, 42)
print("Sample retention and migration OK")

sizes=source.split("override fun onOpen")[1].split("private fun trimLog")[0]
for _ in range(2):
    for trigger, statement in re.findall(r'db.execSQL\((?:"""(.*?)"""|"([^"]+)")\)', sizes, re.S):
        db.execute(trigger or statement)
db.execute("INSERT INTO samples VALUES('trials','伏羲')")
assert db.execute("SELECT bytes FROM sample_sizes WHERE kind='trials'").fetchone()==(12,)
db.execute("UPDATE sample_sizes SET mib=1 WHERE kind='typing'")
db.executemany("INSERT INTO samples VALUES('typing',?)", [('A'*1023,)]*1025)
query=re.search(r'"(SELECT CASE WHEN mib[^"]+)"', source)[1]
assert db.execute(query,('typing',)).fetchone()==(1025*1024-943718,)
db.execute("DELETE FROM samples")
assert db.execute("SELECT sum(bytes) FROM sample_sizes").fetchone()==(0,)
print("UTF-8 log sizes, count eviction and cleanup OK")
