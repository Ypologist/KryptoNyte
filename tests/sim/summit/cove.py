#!/usr/bin/env python3
"""Check round values, disabled state, overlap and port sharing."""
from argparse import ArgumentParser
from collections import Counter
from pathlib import Path
import subprocess
from inlet import test,check


def rate(out,mode,width):
    elf=out/'cove.elf'
    syms=subprocess.check_output(['riscv64-unknown-elf-nm',elf],text=True)
    groups={r[2]:int(r[0],16) for line in syms.splitlines() if len(r:=line.split())==3}
    rows=[r.split() for r in (out/f'cove-{mode}.trace').read_text().splitlines()]
    for name,n in [('independent',192),('dependent',64)]:
        base=groups[name]
        sample=[(int(r[0]),int(r[3],16),int(r[4],16)) for r in rows if base<=int(r[3],16)<base+4*n]
        check(len(sample)==n,(name,len(sample)))
        for j,(_,pc,word) in enumerate(sample):
            rd=12 if n==64 else 16+j%12
            check(pc==base+4*j and word==(0xa2112077 | rd<<7),(pc,word))
        times=[t for t,_,_ in sample]
        gaps=Counter(b-a for a,b in zip(times,times[1:]))
        print(mode,name,n,'retirement span',times[-1]-times[0]+1,dict(sorted(gaps.items())))
    grants=[tuple(map(int,r.split()[1:])) for r in (out/f'cove-{mode}.vectors').read_text().splitlines()
            if r.startswith('G ')]
    # This fixture has no other vector arithmetic. Loads execute via
    # the precise element path, so every vector grant here is a round.
    check(all(int(r[4],16)&0x7f!=87 or (int(r[4],16)>>12)&7==7 for r in rows),mode)
    hist=Counter(v for _,v,_ in grants)
    check(max(hist)==width,(mode,width,hist))
    print(mode,'round grant histogram on shared arithmetic edges',dict(sorted(hist.items())))
    mixed=sum(v>0 and f>0 for _,v,f in grants)
    check(mixed>0,(mode,mixed))
    print(mode,'mixed edges',mixed,'width',width)


if __name__=='__main__':
    parser=ArgumentParser()
    parser.add_argument('sim',type=Path)
    parser.add_argument('out',type=Path)
    parser.add_argument('--reference-only',action='store_true')
    parser.add_argument('--width',type=int,choices=(2,6),default=2)
    args=parser.parse_args()
    args.out.mkdir(parents=True,exist_ok=True)
    for name,traps in [('cove',[]),('cove-state',[2,2,2])]:
        test(args,name,traps,isa='rv64gcv_zvkned')
    if not args.reference_only:
        for mode in ['direct','terrace']:
            rate(args.out,mode,args.width)
