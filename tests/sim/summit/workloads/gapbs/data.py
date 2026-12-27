"""Deterministic connected undirected graph with sorted CSR neighborhoods."""
import sys
from pathlib import Path
n=int(sys.argv[1])
assert n in (256,2048,8192)
edges=set()
def join(i,j):
    if i!=j:edges.add(tuple(sorted((i,j))))
state=47
for i in range(n):
    join(i,(i+1)%n)
    for j in range(3):
        state=(state*1664525+1013904223) & 0xffffffff
        join(i, (state*n)>>32)
adj=[[] for _ in range(n)]
with open('graph.el','w') as out:
    for i,j in sorted(edges):
        print(i,j,file=out)
        adj[i].append(j)
        adj[j].append(i)
idx,vals=[0],[]
for a in adj:
    vals.extend(sorted(a))
    idx.append(len(vals))
with open('graph.inc','w') as dest:
    print(f'constexpr int countV={n}, countE={len(vals)};',file=dest)
    for name,data in (('offsets',idx),('neighbors',vals)):
        print('static unsigned '+name+'[] = {'+','.join(map(str,data))+'};',file=dest)
print(n,len(edges),len(vals),min(map(len,adj)),max(map(len,adj)))
