"""Count retirement at two unmodified GAPBS kernel boundaries."""
from pathlib import Path
import csv, hashlib, subprocess as sp, re
from verify import validate
if not __debug__:
    raise RuntimeError('run without -O')
validate(Path.cwd(),Path.cwd()/'upstream')
def fields(s):
    return dict(k.split('=',1) for k in s.split() if '=' in k)
def hashfile(p):
    return hashlib.sha256(Path(p).read_bytes()).hexdigest()
assert Path('rtl.rc').read_text().strip()=='0'
assert 'Verification:           PASS' in Path("official-native.log").read_text()
nm=sp.check_output(['riscv64-unknown-elf-nm','kernel.elf'],text=True)
def symbol(n):
    return int(re.search(r'^([0-9a-f]+) T '+n+'$',nm,re.M)[1],16)
lo,hi=symbol('bfs_begin'),symbol('bfs_end')
m=Path('manifest').read_text().splitlines()[0].split()
base=None
data=[]
for k,policy in [('reach8',None),('reach10',None),('plain',0),('stride',1),('indexed',2),('combined',3)]:
    text=Path(k+'.log').read_text().splitlines()
    def row(prefix):
        a=[s for s in text if s.startswith(prefix)]
        assert len(a)==1,(prefix,len(a))
        return fields(a[0])
    s=row('shared mode=')
    assert s['traps']=='0,0' and s['mode']=='terrace' and s['exit']==s['visible']=='1'
    assert row('grove h=0 policy=1 timed=0 ')['policy']=='1'
    assert row('relay h=0')['policy']==row('fold h=0')['mode']=='0'
    retired=int(row('matched=')['matched'])
    assert s['retired']==f'{retired},0'
    assert int(row('delivery bytes=')['width'])==(8 if k=='reach8' else 10)
    count=0
    start=end=last=-1
    a=b=-1
    h=hashlib.sha256()
    with open(k+'.trace','rb') as f:
        for i,line in enumerate(f):
            cycle,tail=line.split(b' ',1)
            h.update(tail)
            t=int(cycle)
            assert t>=last
            pc=int(tail.split()[2],16)
            if pc==lo:
                assert a==-1
                a=i;start=t
            if pc==hi:
                assert b==-1
                # Exclude the end marker, retaining the prior commit edge.
                b=i;end=last
            last=t
            count+=1
    assert retired==count and 0<a<b<count and 0<start<end
    whole=int(s['cycles'])
    insns=b-a
    cycles=end-start+1
    signature=(retired,h.hexdigest(),a,b,insns)
    if base is None:base=signature
    assert base==signature
    d=dict(nodes=m[0],edges=m[1],mode=k,elf=hashfile('kernel.elf'),parents=hashfile('answer.inc'),
           events=h.hexdigest(),retired=count,whole=whole,firstIndex=a,endIndex=b,begin=hex(lo),stop=hex(hi),
           first=start,last=end,instructions=insns,cycles=cycles,ipc=f'{insns/cycles:.9f}')
    if policy is not None:
        assert row('weave h=0 ')['enabled']==row('tide h=0 ')['enabled']=='0'
        for kind in ['stride','graph']:
            p=row(f'brook policy={policy} kind={kind} ')
            assert int(p['offers'])==sum(int(p[c]) for c in ('busy','hit','allocated'))
            assert int(p['allocated'])==sum(int(p[c]) for c in ('useful','late','store','evicted','resident','pending'))
            d.update({kind+'_'+u:int(v) for u,v in p.items() if u not in ('policy','kind')})
    print(k,count,whole,insns,cycles,d['ipc'],flush=True)
    data.append(d)
assert data[1]['cycles']==data[2]['cycles'] and data[1]['whole']==data[2]['whole']
with open('results.csv','w') as f:
    w=csv.DictWriter(f,fieldnames=list(data[-1]),lineterminator='\n')
    w.writeheader()
    w.writerows(data)
