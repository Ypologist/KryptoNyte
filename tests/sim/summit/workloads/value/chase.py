"""Produce equal-length positive and negative controls, including a full sum."""
from pathlib import Path
import sys

n = int(sys.argv[1])
assert n in (8, 256)
order = list(range(n))
seed = 47
for i in range(n - 1, 1, -1):
    seed = (1664525 * seed + 1013904223) & 0xffffffff
    j = 1 + ((i * seed) >> 32)
    order[i], order[j] = order[j], order[i]
assert sorted(order) == list(range(n)) and order[0] == 0
succ = dict(zip(order, order[1:] + order[:1]))
with Path('links.inc').open('x') as out:
    for i in range(256):
        print(f'.quad chain+{16 * succ.get(i,i)}, {i + 1}', file=out)
    print(f'answer: .quad {8192 // n * sum(range(1, n + 1))}', file=out)
