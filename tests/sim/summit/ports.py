#!/usr/bin/env python3
"""Compare bank count, hit lookup count and shared miss-record capacity."""
from argparse import ArgumentParser
from collections import Counter
from pathlib import Path
import csv
import re
import subprocess as sp
from regression import FIX, compare, run


def measure(name, sim, stride, latency, wait):
    elf = args.out/f's{stride}.elf'
    ref = elf.with_suffix('.ref')
    label = f'{name}-{stride}-{latency}-{wait}'
    trace = args.out/(label+'.trace')
    result = sp.run([sim,'--elf',elf,'--harts','1','--latency',str(latency),
                     '--cycles','100000','--wait',str(wait),'--trace',trace,'--spike',ref],
                    text=True,stderr=sp.PIPE,timeout=60)
    (args.out/(label+'.log')).write_text(result.stderr)
    result.check_returncode()
    n = compare(ref,trace)
    stats = {k:int(v) for k,v in re.findall(r'(\w+)=(\d+)',result.stderr)}
    assert n==stats['matched']==stats['retired'] and stats['exit']==stats['visible']==1
    assert stats['mshr'] <= (8 if name=='OneRecord' else 16)
    assert stats['traps']==0
    # Check accepted bank transactions separately from the retirement log.
    # Include two verification loads, six subword probes and three reloads.
    # Three partial stores and the final mailbox store use these banks too.
    assert stats['loads']==768+2+6+3 and stats['stores']==384+3+1
    assert stats['hit']+stats['forward']==stats['loads']
    if 'backingWrites' in stats:
        assert stats['backingWrites']==stats['stores'] and stats['pendingStores']==0
    loads,stores = Counter(),Counter()
    for line in trace.read_text().splitlines():
        cycle,_,_,pc,bits,*_=line.split()
        if start<=int(pc,16)<start+64*32:
            op=int(bits,16)&127
            if op==3:
                loads[int(cycle)]+=1
            elif op==35:
                stores[int(cycle)]+=1
    assert sum(loads.values())==768 and sum(stores.values())==384
    full = sorted(c for c,k in loads.items() if k==4 and stores[c]==2)
    streak = best = 0
    for i,c in enumerate(full):
        streak = streak+1 if i and c==full[i-1]+1 else 1
        best = max(best,streak)
    extras = stats.get('secondaryHits',0)
    if stride==64:
        if name=='ReadPair':
            assert extras>0
            if latency==1 and not wait:
                assert best>=32
        else:
            assert not full and not extras
    if stride==32 and name=='FourBanks':
        assert not full
    return dict(preset=name,stride=stride,beat=latency,wait=wait,retired=n,cycles=stats['cycles'],
                full=len(full),longest=best,secondary=extras,contended=stats['contended'],
                stalls=stats['stalls'],peak_misses=stats['mshr'],full_mshr=stats['full'])


if __name__=='__main__':
    p=ArgumentParser()
    p.add_argument('out',type=Path)
    p.add_argument('control',type=Path)
    p.add_argument('extra',type=Path)
    p.add_argument('--four',type=Path)
    p.add_argument('--one',type=Path)
    args=p.parse_args()
    args.out.mkdir(parents=True,exist_ok=True)
    with (args.out/'ports.csv').open('w',newline='') as f:
        writer=None
        for stride in (64,32):
            elf=args.out/f's{stride}.elf'
            ref=elf.with_suffix('.ref')
            run('clang','--target=riscv64-unknown-elf','-march=rv64gc','-mabi=lp64d',
                f'-DSTRIDE={stride}','-nostdlib','-fuse-ld=lld',f'-Wl,-T,{FIX/"link.ld"}',
                FIX/'ports.S','-o',elf)
            run('spike','-m256','--isa=rv64gc','--priv=msu','--log-commits',f'--log={ref}',elf)
            nm = sp.check_output(['riscv64-unknown-elf-nm',elf],text=True)
            start=int(re.search(r'^([0-9a-f]+) \w kernel$',nm,re.M)[1],16)
            for name,sim in [('Control',args.control),('ReadPair',args.extra),
                             ('FourBanks',args.four),('OneRecord',args.one)]:
                if sim is None:
                    continue
                for latency,wait in [(1,0),(8,0),(8,5)]:
                    row=measure(name,sim,stride,latency,wait)
                    if writer is None:
                        writer=csv.DictWriter(f,fieldnames=list(row),lineterminator='\n')
                        writer.writeheader()
                    writer.writerow(row)
                    f.flush()
                    print(*row.values(),flush=True)
