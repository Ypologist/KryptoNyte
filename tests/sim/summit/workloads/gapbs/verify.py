"""Independent graph and parent validation before using a guest trace."""
from collections import deque
from hashlib import sha256
from pathlib import Path
from tempfile import TemporaryDirectory
import re
import subprocess as sp
import sys

def check(ok, where):
    if not ok:
        raise ValueError(where)

def array(source,name):
    words,=re.findall(r'\b'+name+r'\[\]\s*=\s*\{([^}]*)\}',source)
    return list(map(int,words.rstrip(',').split(',')))

def valid_parents(adjacency,parents):
    n=len(adjacency)
    dist=[None]*n
    dist[0]=0
    q=deque([0])
    while q:
        x=q.popleft()
        for v in adjacency[x]:
            if dist[v] is None:
                dist[v]=dist[x]+1
                q.append(v)
    check(None not in dist and len(parents)==n and parents[0]==0,'source and reachability')
    for v,p in enumerate(parents[1:],start=1):
        check(p in adjacency[v] and dist[p]+1==dist[v],('parent',v,p))

def validate(d,upstream):
    manifest=(d/'manifest').read_text().splitlines()
    n,m,k,mind,maxd=map(int,manifest[0].split())
    files={name:s for s,name in map(str.split,manifest[1:])}
    check(len(files)==len(manifest)-1==4 and set(files)=={'answer.inc','graph.el','graph.inc','kernel.elf'},'manifest keys')
    for name,s in files.items():
        check(sha256((d/name).read_bytes()).hexdigest()==s,name)
    for _ in range(2):
        with TemporaryDirectory() as tmp:
            meta=sp.check_output([sys.executable,'-B',Path(__file__).resolve().with_name('data.py'),str(n)],cwd=tmp,text=True)
            check(meta.strip()==manifest[0],'size')
            for name in ('graph.el','graph.inc'):
                check((d/name).read_bytes()==Path(tmp,name).read_bytes(),name)
    csr=(d/'graph.inc').read_text()
    offsets=array(csr,'offsets')
    neighbors=array(csr,'neighbors')
    edges=[tuple(map(int,row.split())) for row in (d/'graph.el').read_text().splitlines()]
    check(len(edges)==len(set(edges))==m and len(neighbors)==k==2*m,'edge count')
    check(len(offsets)==n+1 and offsets[0]==0 and offsets[-1]==k,'limits')
    adjacency=[set() for _ in range(n)]
    for i,j in edges:
        check(0<=i<j<n,'vertex')
        adjacency[i].add(j)
        adjacency[j].add(i)
    for i,x in enumerate(adjacency):
        a,b=offsets[i:i+2]
        check(b>=a and sorted(x)==neighbors[a:b],'CSR')
    check((min(map(len,adjacency)),max(map(len,adjacency)))==(mind,maxd),'bounds')
    parents=array((d/'answer.inc').read_text(),'expected')
    valid_parents(adjacency,parents)
    wrong=parents.copy()
    wrong[1]=1
    try:
        valid_parents(adjacency,wrong)
    except ValueError:
        pass
    else:
        raise ValueError('accepted self-parent')
    check((d/'answer.inc').read_bytes()==sp.check_output([d/'native'],cwd=d),'native verifier')
    for log in ((d/'official-native.log').read_text(),sp.check_output([upstream,'-f',d/'graph.el','-s','-r','0','-n','1','-v'],text=True)):
        check(f'Graph has {n} nodes and {m} undirected edges' in log and re.findall(r'Verification:\s+(\w+)',log)==['PASS'],'upstream')
    print(n,m,files['graph.el'],files['kernel.elf'],'matched, 2 regenerations, native and independent shortest-path checks, negative control')

if __name__=='__main__':
    validate(Path.cwd(),Path.cwd()/'upstream')
