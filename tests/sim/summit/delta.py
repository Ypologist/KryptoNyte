#!/usr/bin/env python3
"""Run the binary16 probes through the same typed-retirement and vector checks as Inlet."""
from argparse import ArgumentParser
from collections import Counter
from pathlib import Path
import subprocess
from inlet import test,check


def rates(elf,trace):
    syms = subprocess.check_output(['riscv64-unknown-elf-nm',elf],text=True)
    starts = sorted(int(r[0],16) for line in syms.splitlines()
                    if len(r:=line.split())==3 and r[2].startswith('measure_'))
    check(len(starts)==20,starts)
    rows = [r.split() for r in trace.read_text().splitlines()]
    data = {int(r[3],16):(int(r[0]),int(r[4],16)) for r in rows}
    for k,base in enumerate(starts):
        vector = k>=10
        count = 96 if k%10<5 else 32
        op = k%5
        group = [data[p] for p in range(base,base+4*count,4)]
        for j,(_,word) in enumerate(group):
            if vector:
                check(word&0x707f==0x1057 and word>>26==(0,36,44,32,19)[op],word)
            else:
                check((word&127)==(67 if op==2 else 83) and word>>25&3==2,word)
                if op!=2:
                    check(word>>27==(0,2,None,3,11)[op],word)
            check((word>>7&31)==(8+j%24 if count==96 else 8),word)
        times = [t for t,_ in group]
        gaps = Counter(b-a for a,b in zip(times,times[1:]))
        check(min(gaps)>=0,base)
        print('vector' if vector else 'scalar',('add','mul','acc','div','sqrt')[op],
              'rotating' if count==96 else 'chain',count,'retirement span',
              times[-1]-times[0]+1,'gaps',dict(sorted(gaps.items())))


if __name__=='__main__':
    parser = ArgumentParser()
    parser.add_argument('sim',type=Path)
    parser.add_argument('out',type=Path)
    parser.add_argument('--reference-only',action='store_true')
    args=parser.parse_args()
    args.out.mkdir(parents=True,exist_ok=True)
    for name,traps in [('delta',[]),('delta-round',[]),('delta-restart',[5,7]),('delta-rates',[])]:
        test(args,name,traps,isa='rv64gcv_zfh_zvfh')
    if not args.reference_only:
        for mode in ['direct','terrace']:
            # CSRRW x8,fflags,x0 reports and clears every instruction's flags.
            rows = [line.split() for line in (args.out/f'delta-round-{mode}.trace').read_text().splitlines()]
            samples = [int(row[6],16) for row in rows if int(row[4],16)==0x00101473]
            check(len(samples)==5*16*15,(mode,len(samples)))
            check(set(samples)>={0,1,3,5,8,16},mode)
            print(mode,'flag reads',len(samples),'histogram',dict(sorted(Counter(samples).items())))
        rates(args.out/'delta-rates.elf',args.out/'delta-rates-direct.trace')
