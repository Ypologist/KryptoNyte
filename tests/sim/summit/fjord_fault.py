#!/usr/bin/env python3
"""Check scalar FP loads and stores across precise handoffs and Sv39 remaps."""
from argparse import ArgumentParser
import os
from pathlib import Path
import re
import subprocess as sp

from regression import FIX, compare, run
from revalidate import check


def build(path,name):
    source='atlas-remap' if name=='fjord-remap' else name
    obj=path/(name+'.o')
    elf=obj.with_suffix('.elf')
    ref=obj.with_suffix('.spike')
    run('clang','--target=riscv64-unknown-elf','-march=rv64gc','-mabi=lp64d',
        '-DFJORD_TRANSFER','-c',FIX/(source+'.S'),'-o',obj)
    run('ld.lld','-T',Path(__file__).parent/'workloads/link.ld',obj,'-o',elf)
    sp.run(['spike','-m256','--isa=rv64gc','--priv=msu','--log-commits',
            f'--log={ref}',elf],check=True,timeout=10)
    symbols=sp.check_output(['riscv64-unknown-elf-nm',elf],text=True)
    addresses={s[2]:int(s[0],16) for l in symbols.splitlines() if len(s:=l.split())==3}
    # Compare exactly through the successful host write. Exclude later HTIF polling.
    commits=[]
    for l in ref.read_text().splitlines():
        if re.match(r'core\s+0: \d 0x',l):
            commits.append(l)
            if f" mem 0x{addresses['tohost']:016x} " in l:
                check(int(l.split()[-1],16)==1,l)
                break
    else:
        raise ValueError('missing publication')
    return elf,ref,addresses,len(commits)


def trial(args,name):
    elf,ref,symbols,count=build(args.out,name)
    simple=name=='fjord-fault'
    expectations=[('disabled_load',2),('disabled_store',2),('bad_load',4),('bad_store',6)] \
        if simple else [('fail_store',15)]
    print(name,'Spike through publication',count)
    if args.reference_only:
        return
    # Exercise both the snoop path and the reread policy, including a
    # distorted-delay cache run with tentative values and address speculation.
    for memory,wait in [('direct',0),('terrace',5)]:
        label=f'{name}-{memory}'
        trace=args.out/(label+'.trace')
        report=trace.with_suffix('.log')
        extra=['--direct'] if memory=='direct' else ['--reread']
        env={k:v for k,v in os.environ.items() if not k.startswith(('SUMMIT_','TERRACE_'))}
        env.update(SUMMIT_RELAY='3',SUMMIT_FOLD='3',SUMMIT_GROVE='2',SUMMIT_WEAVE='1',
                   SUMMIT_TIDE='1',SUMMIT_AHEAD='2',SUMMIT_LATE='1')
        with report.open('w') as f:
            sp.run([args.sim,'--elf',elf,'--cycles','200000','--trace',trace,
                    '--wait',str(wait),*extra],env=env,stdout=f,stderr=f,timeout=420,check=True)
        check(compare(ref,trace)==count,label)
        text=report.read_text()
        check('exit=1 visible=1' in text and 'shared mode='+memory+' ' in text,label)
        traps=[tuple(int(k,16) for k in t) for t in re.findall(
            r'^trap h0 cycle=\d+ pc=(\w+) cause=(\w+) tval=(\w+)$',text,re.M)]
        check([(pc,cause) for pc,cause,_ in traps]==[(symbols[tag],v) for tag,v in expectations],traps)
        if simple:
            check([t[2] for t in traps[-2:]]==[symbols['words']+1,symbols['words']+2],traps)
        else:
            check(traps[0][2]==0x40000008,traps)
        lines=re.findall(r'^fjord h=0 loads=(\d+) stores=(\d+) forwarded=(\d+) replay=(\d+)$',text,re.M)
        if args.control:
            check(not lines,'unexpected wide transfer counters on control')
        else:
            check(len(lines)==1,(label,lines))
            loads,stores,_,retries=map(int,lines[0])
            if simple:
                # The disabled and misaligned instructions do not retire.
                # The final FSD to the host word must also remain precise.
                check((loads,stores)==(1,2) and retries>=2,(label,lines))
            else:
                check(loads>100 and stores>100 and retries>0,(label,lines))
        print(label,'matched',count,'causes',[t[1] for t in traps],lines)


def main():
    p=ArgumentParser()
    p.add_argument('sim',type=Path)
    p.add_argument('out',type=Path)
    p.add_argument('--control',action='store_true')
    p.add_argument('--reference-only',action='store_true')
    args=p.parse_args()
    args.out.mkdir(parents=True)
    for name in ('fjord-fault','fjord-remap'):
        trial(args,name)


if __name__=='__main__':
    main()
