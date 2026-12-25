#!/usr/bin/env python3
"""Compare tagged arithmetic recurrence at the visible retirement boundary."""
from argparse import ArgumentParser
from collections import Counter
from pathlib import Path
from regression import FIX, run

args = ArgumentParser()
args.add_argument('out', type=Path)
args.add_argument('sim', type=Path, nargs='+')
opt = args.parse_args()
opt.out.mkdir(parents=True,exist_ok=True)
source = r"""
.option norvc
.option norelax
.section .text.init,"ax"
.global _start,tohost,fromhost
_start:
    li t0,0x6000
    csrs mstatus,t0
    li s0,7
    li s1,1
    fcvt.d.l f0,s0
    fcvt.d.l f1,s1
    fcvt.d.l f2,x0
kernel:
    .rept 64
    OP
    .endr
    fmv.x.d t2,f0
    li t3,0x401c000000000000
    bne t2,t3,fail
    li t0,7
    bne s0,t0,fail
    li t1,1
    j stop
fail:
    li t1,3
stop:
    la t0,tohost
    sd t1,0(t0)
1:  j 1b
.section .tohost,"aw"
.balign 8
tohost: .dword 0
fromhost: .dword 0
"""
ops = {'add':'addi s0,s0,0','mul':'mul s0,s0,s1','div':'div s0,s0,s1',
       'divw':'divw s0,s0,s1','fmadd':'fmadd.d f0,f0,f1,f2,rne'}
for name, op in ops.items():
    src = opt.out / (name+'.S')
    src.write_text(source.replace('    OP','    '+op))
    elf = src.with_suffix('.elf')
    ref = src.with_suffix('.ref')
    run('clang','--target=riscv64-unknown-elf','-march=rv64gc','-mabi=lp64d',
        '-nostdlib','-fuse-ld=lld',f'-Wl,-T,{FIX / "link.ld"}',src,'-o',elf)
    run('spike','--isa=rv64gc','--priv=msu','-m256','--log-commits',f'--log={ref}',elf)
    for sim in opt.sim:
        trace = opt.out / (name+'-'+sim.name+'.trace')
        run(sim,'--elf',elf,'--spike',ref,'--cycles','500000','--trace',trace)
        rows = [s.split() for s in trace.read_text().splitlines()]
        word, n = Counter(s[4] for s in rows).most_common(1)[0]
        cycles = [int(s[0]) for s in rows if s[4]==word]
        assert len(cycles)==64
        hist = Counter(b-a for a,b in zip(cycles,cycles[1:]))
        print(sim.name,name,word,n,sorted(hist.items()),flush=True)
