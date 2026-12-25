#!/usr/bin/env python3
"""Check a changed next-block target at an identical fetch address."""
from argparse import ArgumentParser
from pathlib import Path
import re
import subprocess as sp
from regression import FIX, run, compare

p=ArgumentParser()
p.add_argument('out',type=Path)
p.add_argument('paired',type=Path)
p.add_argument('split',type=Path)
args=p.parse_args()
args.out.mkdir(parents=True,exist_ok=True)
elf=args.out/'changed.elf'
ref=elf.with_suffix('.ref')
run('clang','--target=riscv64-unknown-elf','-march=rv64gc','-mabi=lp64d',
    '-nostdlib','-fuse-ld=lld',f'-Wl,-T,{FIX/"link.ld"}',FIX/'next-packet.S','-o',elf)
run('spike','--isa=rv64gc','--priv=msu','-m256','--log-commits',f'--log={ref}',elf)
symbols = {n:int(a,16) for a,k,n in (line.split() for line in
           sp.check_output(['riscv64-unknown-elf-nm',elf],text=True).splitlines())}
base=symbols['site']
assert base%128==0 and symbols['old_path']==base+64 and symbols['new_path']==base+192
for name,sim in [('paired',args.paired),('split',args.split)]:
    for wait in (0,1,5,11):
        log=args.out/f'{name}-{wait}.log'
        trace=log.with_suffix('.trace')
        with log.open('w') as fd:
            sp.run([sim,'--elf',elf,'--wait',str(wait),'--trace',trace,
                    '--cycles','30000','--spike',ref],stderr=fd,check=True,timeout=40)
        stats={k:int(n) for k,n in re.findall(r'(\w+)=(\d+)',log.read_text())}
        assert stats['matched']==stats['retired']==compare(ref,trace)
        assert stats['exit']==1 and not stats['traps']
        events=[(int(row[3],16),int(row[4],16)) for row in
                (s.split() for s in trace.read_text().splitlines())]
        assert [raw for pc,raw in events if pc==base]==[0x0400006f]*8+[0x0c00006f]*8
        assert [pc-base for pc,_ in events if pc-base in (64,192)]==[64]*8+[192]*8
        assert all(pc!=symbols['poison'] for pc,_ in events)
        if name=='split':
            assert 0 < stats['stale'] <= min(stats['discard'],stats['learned']) <= stats['checked']
        print(name,wait,stats['cycles'],stats['retired'],stats.get('stale',0))
