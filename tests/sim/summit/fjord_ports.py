#!/usr/bin/env python3
"""Use the same ten-wide port monitor for scalar FP data and integer data."""
from argparse import ArgumentParser
import csv
import os
from pathlib import Path
import re

from census import DATA, guest
from confluence import build, check, golden, intervals, program, run


# 96 groups, four independent reads and two independent writes per group.
# Each context has a disjoint page. The later integer loads check the
# last two raw payloads. No numerical conversion can change either value.
BODY = """
    li t0,0x6000
    csrs mstatus,t0
    la s0,lines
    slli t0,a0,12
    add s0,s0,t0
    addi t4,a0,21
    addi t5,a0,23
    fmv.d.x f4,t4
    fmv.d.x f5,t5
    li s1,12
1:  .rept 8
    fld f0,0(s0)
    fld f1,72(s0)
    fld f2,144(s0)
    fld f3,216(s0)
    fsd f4,288(s0)
    fsd f5,360(s0)
    .endr
    addi s1,s1,-1
    bnez s1,1b
    fence rw,rw
    ld t0,288(s0)
    ld t1,360(s0)
    bne t0,t4,fail
    bne t1,t5,fail
"""


def cases(args,n):
    label='fpstream'
    if args.reference_only:
        elf=build(args.out,f'{label}-{n}',program(BODY,n)+DATA)
        ref=elf.with_suffix('.spike')
        run('spike',f'-p{n}','-m256','--isa=rv64gc','--priv=msu','--log-commits',f'--log={ref}',elf)
        print(n,'reference payloads',list(map(len,intervals(golden(ref),elf,n))))
        return
    for row in guest(args,label,n,BODY):
        tag=f"{label}-{n}-{row['memory']}"
        text=(args.out/(tag+'.log')).read_text()
        records=re.findall(r'^fjord h=(\d+) loads=(\d+) stores=(\d+) forwarded=(\d+) replay=(\d+)$',
                           text,re.M)
        if args.control:
            check(not records,'unexpected Fjord counters on control')
        else:
            check([tuple(map(int,r)) for r in records]==[(h,384,192,0,0) for h in range(n)],
                  (tag,records))
            if row['memory']=='direct':
                check(row['longest42']>=2,'no sustained four reads and two writes')
        yield row


def main():
    p=ArgumentParser(description=__doc__)
    p.add_argument('sim',type=Path)
    p.add_argument('out',type=Path)
    p.add_argument('--control',action='store_true')
    p.add_argument('--check',action='store_true')
    p.add_argument('--reference-only',action='store_true')
    args=p.parse_args()
    args.out.mkdir(parents=True,exist_ok=args.check)
    for k in list(os.environ):
        if k.startswith(('SUMMIT_','TERRACE_')):
            del os.environ[k]
    os.environ.update(SUMMIT_GROVE='1',SUMMIT_FOLD='3',SUMMIT_WEAVE='1',SUMMIT_LATE='1')
    rows=[r for n in (1,2) for r in cases(args,n)]
    if args.reference_only:
        return
    out=args.out/'totals.csv'
    if args.check:
        check(list(csv.DictReader(out.read_text().splitlines()))==
              [{k:str(v) for k,v in row.items()} for row in rows],'totals changed')
    else:
        with out.open('x',newline='') as f:
            writer=csv.DictWriter(f,list(rows[0]),lineterminator='\n')
            writer.writeheader()
            writer.writerows(rows)


if __name__=='__main__':
    main()
