#!/usr/bin/env python3
"""Measure FMA addend edges independently of multiplicand edges on one image."""
from argparse import ArgumentParser
from collections import Counter
from pathlib import Path
import os
import re
import subprocess as sp

from confluence import build
from regression import compare, run


def require(test, diagnostic):
    if not test:
        raise ValueError(diagnostic)


def fragment(fmt):
    return f"""
    li t0,1
    fcvt.{fmt}.w f1,t0
    fcvt.{fmt}.w f0,zero
    fcvt.{fmt}.w f2,zero
    fence.i
chain_{fmt}:
    .rept 64
    fmadd.{fmt} f0,f1,f1,f0,rne
    .endr
    fence.i
    fcvt.w.{fmt} t0,f0,rne
    li t1,64
    bne t0,t1,fail
    fence.i
factor_{fmt}:
    .rept 64
    fmadd.{fmt} f0,f0,f1,f2,rne
    .endr
    fence.i
    fcvt.w.{fmt} t0,f0,rne
    li t1,64
    bne t0,t1,fail
    fence.i
product_{fmt}:
    .rept 24
    fmul.{fmt} f0,f1,f1,rne
    fmadd.{fmt} f0,f1,f1,f0,rne
    fence.i
    .endr
    fcvt.w.{fmt} t0,f0,rne
    li t1,2
    bne t0,t1,fail

    # The dependent FMA must use the once-rounded nontrivial result.
    li t0,3
    fcvt.{fmt}.w f3,t0
    fdiv.{fmt} f4,f1,f3,rne
    fsgnjn.{fmt} f5,f1,f1
    .rept 16
    fmadd.{fmt} f4,f4,f3,f5,rne
    fmadd.{fmt} f4,f3,f1,f4,rne
    .endr
    # An older branch cancels a product and its early consumer.
    csrw fflags,zero
    li t0,37
    li t1,7
    div t2,t0,t1
    bnez t2,landing_{fmt}
    fmul.{fmt} f4,f1,f1,rne
    fmadd.{fmt} f4,f3,f1,f4,rne
    fdiv.{fmt} f0,f1,f2,rne
landing_{fmt}:
    csrr t0,fflags
    bnez t0,fail
"""


PROGRAM = """
.option norvc
.option norelax
.section .text.init,"ax"
.globl _start,tohost,fromhost
_start:
    li t0,0x6000
    csrs mstatus,t0
""" + fragment('s') + fragment('d') + """
    li t0,1
    j emit
fail:
    li t0,3
emit:
    la t1,tohost
    sd t0,0(t1)
1:  j 1b
.section .tohost,"aw"
.balign 8
tohost: .dword 0
fromhost: .dword 0
"""


def main():
    p = ArgumentParser(description=__doc__)
    p.add_argument('sim',type=Path)
    p.add_argument('out',type=Path)
    p.add_argument('--reference-only',action='store_true')
    a = p.parse_args()
    a.out.mkdir(exist_ok=True,parents=True)
    elf = build(a.out,'addends',PROGRAM)
    ref = elf.with_suffix('.spike')
    run('spike','--isa=rv64gc','--priv=msu','-m256','--log-commits',f'--log={ref}',elf)
    if a.reference_only:
        return
    sym = {s[2]:int(s[0],16) for line in sp.check_output(
        ['riscv64-unknown-elf-nm',elf],text=True).splitlines() if len(s:=line.split())==3}
    for delay in (0,5):
        for mode in (0,1):
            base = f'acc-{delay}-{mode}'
            log, trace = [a.out/(base+'.'+ext) for ext in ('log','trace')]
            env = dict(os.environ,SUMMIT_LATE=str(mode))
            env.pop('SUMMIT_DIRECT',None)
            flags = [] if delay else ['--direct']
            with log.open('w') as f:
                sp.run([a.sim,'--elf',elf,'--cycles','100000','--trace',trace,
                        '--wait',str(delay),*flags],stdout=f,stderr=f,env=env,check=True,timeout=480)
            n = compare(ref,trace)
            text = log.read_text()
            require('exit=1 visible=1' in text,base)
            promised = int(re.search(rf'^estuary mode={mode} late=(\d+),0$',text,re.M)[1])
            require((promised>0)==bool(mode),base)
            edge = {int(record[3],16):int(record[0]) for line in trace.read_text().splitlines()
                    if (record:=line.split())}
            print(base,n,'retires',promised,'early grants')
            for fmt in ('s','d'):
                for label in ('chain','factor','product'):
                    addr = sym[label+'_'+fmt]
                    count, step = (24,12) if label=='product' else (63,4)
                    histogram=Counter(edge[addr+j*step+4]-edge[addr+j*step] for j in range(count))
                    print(fmt,label,dict(sorted(histogram.items())))
                    if not delay:
                        gap = 4 - (2 if mode and label!='factor' else 0)
                        # Product-to-FMA retirement spacing also reflects
                        # four FMA stages vs three multiply stages.
                        if label=='product' and mode:
                            gap += 1
                        require(histogram[gap] >= count-2,(base,fmt,label,histogram))


if __name__=='__main__':
    main()
