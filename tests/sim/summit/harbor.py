#!/usr/bin/env python3
"""Test pooled RV64M start positions with one and two active contexts."""
from argparse import ArgumentParser
from collections import Counter
import csv
from pathlib import Path
from tempfile import TemporaryDirectory

from census import measure
from confluence import build, check, execute, golden, intervals, program, run

# Keep the two source values live and different in each context. Destination
# reuse stresses physical tags. No divide depends on a preceding quotient.
PREFIX = """
    li a1,0x46ef175322455639
    add a1,a1,a0
    addi a2,a0,29
"""
PRODUCTS = """
    .rept 16
    mul t0,a1,a2
    mulhu t1,a1,a2
    mulw t2,a1,a2
    mulhsu t3,a1,a2
    mul t4,a2,a1
    mulh t5,a2,a1
    mul t6,a2,a1
    mulw s2,a2,a1
    .endr
"""
DIVIDES = """
    .rept 8
    divu s3,a1,a2
    rem s4,a1,a2
    .endr
"""
TOGETHER = """
    .rept 8
    divu s3,a1,a2
    rem s4,a1,a2
    mul t0,a1,a2
    mulhu t1,a1,a2
    mulw t2,a1,a2
    mulhsu t3,a1,a2
    mul t4,a2,a1
    mulh t5,a2,a1
    .endr
"""
SPLIT = "\n    bnez a0,other\n"+PRODUCTS+"\n    j done\nother:\n"+DIVIDES+"\ndone:\n"


def probe(args, name, asm, counts):
    n = len(counts)
    code = program(PREFIX+asm,n)
    elf = args.out/(name+'.elf')
    ref = elf.with_suffix('.spike')
    if args.check:
        with TemporaryDirectory() as tmp:
            check(elf.read_bytes()==build(Path(tmp),name,code).read_bytes(),name)
    else:
        build(args.out,name,code)
        run('spike',f'-p{n}','-m256','--isa=rv64gc','--priv=msu','--log-commits',
            f'--log={ref}',elf)
    expected = intervals(golden(ref),elf,n)
    for part,counts_for_hart in zip(expected,counts):
        types = Counter((word>>14)&1 for _,_,word,_,_ in part
                        if word&127 in (0x33,0x3b) and word>>25==1)
        check((types[0],types[1])==counts_for_hart, (name,types))
    for memory,wait,opts in [('direct',0,['--direct']),('cached',5,[])]:
        key = name+'-'+memory
        path = args.out/(key+'.csv')
        if args.check:
            log = path.with_suffix('.log').read_text()
            trace = [line.split() for line in path.with_suffix('.trace').read_text().splitlines()]
        else:
            log,trace = execute(args.sim,elf,key,n,wait,'--grant-log',str(path),*opts)
        check('mode='+('direct' if opts else 'terrace')+' ' in log,key)
        actual = intervals(((int(h),int(pc,16),pr,int(op,16),rd,int(v,16))
                            for _,h,pr,pc,op,rd,v,_ in trace),elf,n)
        check(actual==expected,key)
        data = measure(path,log,trace)
        with path.open(newline='') as f:
            edges = Counter(int(r['complex']) for r in csv.DictReader(f))
        check(max(edges)<=args.width and sum(i*c for i,c in edges.items())>=
              sum(p+d for p,d in counts),(key,edges))
        if memory=='direct' and name in ['products','mixed','dual']:
            check(edges[args.width]>0,(key,edges))
        if n==2 and name=='dual' and memory=='direct':
            check(data['mixed']>0,key)
        print(key,counts,'cycles',data['cycles'],'mixed issue',data['mixed'],
              'complex grants per edge',dict(sorted(edges.items())),flush=True)


if __name__=='__main__':
    p = ArgumentParser()
    p.add_argument('sim',type=Path)
    p.add_argument('out',type=Path)
    p.add_argument('--width',type=int,choices=[2,4],required=True)
    p.add_argument('--check',action='store_true')
    args=p.parse_args()
    args.out.mkdir(exist_ok=True,parents=True)
    probe(args,'products',PRODUCTS,[(128,0)])
    probe(args,'mixed',TOGETHER,[(48,16)])
    probe(args,'dual',TOGETHER,[(48,16)]*2)
    probe(args,'split',SPLIT,[(128,0),(0,16)])
