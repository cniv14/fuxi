"""Convert Unicode 17.0 emoji-test.txt into the IME's compact category data.
Source https://www.unicode.org/Public/17.0.0/emoji/emoji-test.txt
"""
import sys
from pathlib import Path
from collections import defaultdict

names = dict(zip(('Smileys & Emotion','People & Body','Component','Animals & Nature',
                  'Food & Drink','Travel & Places','Activities','Objects','Symbols','Flags'),
                 '表情 人物 组件 动物 美食 旅行 活动 物品 符号 旗帜'.split()))
groups = defaultdict(list)
seen = set()
for line in Path(sys.argv[1]).read_text().splitlines():
    if line.startswith('# group: '):
        title = names[line[9:]]
    if line.startswith('# subgroup: '):
        sub = line[12:]
    if '; fully-qualified' not in line and '; component' not in line:
        continue
    emoji = ''.join(chr(int(x,16)) for x in line.split(';')[0].split())
    if emoji in seen:
        continue
    seen.add(emoji)
    category = title
    for prefix, label in [('heart','心情'),('emotion','心情'),('hand','手势'),('body','手势'),
            ('person-role','职业'),('person-sport','运动'),('person-activity','动作'),
            ('person-gesture','姿势'),('person-fantasy','幻想'),('family','家庭'),('plant','植物'),
            ('transport-','交通'),('sky','天气'),('time','时间'),('sport','活动')]:
        if sub.startswith(prefix):
            category = label
            break
    groups[category].append(emoji)
assert len(seen) > 3900 and '👨‍👩‍👧‍👦' in seen
out=Path('app/src/main/assets/palette/emoji.txt')
out.write_text(''.join(name+' '+ ' '.join(items)+'\n' for name,items in groups.items()))
print(len(seen), {n:len(v) for n,v in groups.items()})
