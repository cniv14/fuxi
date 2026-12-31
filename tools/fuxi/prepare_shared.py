"""Prepare a deterministic, document-disjoint FXT2 corpus from licensed JSONL."""
import argparse
import hashlib
import json
from pathlib import Path

from shared_lm import corpus_rows, vocabulary


def prepare(source, output, percent, seed, limit):
    # Hold out whole documents. A repeated sentence in any held-out source
    # takes precedence over all training copies, regardless of token boundaries.
    unique = {}
    count = 0
    for number, row in corpus_rows(source):
        if 'doc' not in row or 'split' in row:
            raise ValueError(f'line {number}: require doc and no preassigned split')
        digest = hashlib.sha256(f"{seed}:{row['doc']}".encode()).digest()
        held = int.from_bytes(digest[:8], 'big') % 100 < percent
        text = ''.join(row['words'])
        item = (not held, digest.hex(), row['words'])
        unique[text] = min(unique.get(text,item), item)
        count += 1
    groups = {'train': [], 'valid': []}
    records = []
    for training, doc, words in sorted(unique.values()):
        split = 'train' if training else 'valid'
        groups[split].append(words)
        records.append(dict(doc=doc, split=split, words=words))
    if not all(groups.values()):
        raise ValueError('empty split after deduplication; add independent documents or adjust seed')
    vocab = set(vocabulary(groups,limit))
    total = sum(len(w) for row in groups['valid'] for w in row)
    missing = sum(c not in vocab for row in groups['valid'] for w in row for c in w)
    if len(vocab)<6 or missing==total:
        raise ValueError('insufficient training vocabulary or no validation coverage')
    payload = ''.join(json.dumps(r,ensure_ascii=False)+'\n' for r in records).encode()
    with output.open('xb') as stream:
        stream.write(payload)
    print('train',len(groups['train']),'valid',len(groups['valid']),
          'duplicates',count-len(records),'valid OOV',f'{missing}/{total}',
          'sha256',hashlib.sha256(payload).hexdigest())


if __name__ == '__main__':
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument('source',type=Path)
    cli.add_argument('output',type=Path)
    cli.add_argument('--valid-percent',type=int,default=10)
    cli.add_argument('--seed',type=int,default=17)
    cli.add_argument('--limit',type=int,default=6000)
    args = cli.parse_args()
    if not 1<=args.valid_percent<=99 or not 6<=args.limit<=201600:
        cli.error('expected valid-percent 1..99 and limit 6..201600')
    try:
        prepare(args.source,args.output,args.valid_percent,args.seed,args.limit)
    except (OSError,ValueError) as error:
        cli.error(str(error))
