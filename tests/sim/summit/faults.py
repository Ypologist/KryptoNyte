#!/usr/bin/env python3
"""Use a hole in Spike memory and two failed direct RAM responses on the DUT."""
from argparse import ArgumentParser
from pathlib import Path
from regression import FIX, compare, run
import subprocess as sp
import re

program = """
.option norvc
.option norelax
.section .text.init,"ax"
.global _start, tohost, fromhost
_start:
    la t0,handle
    csrw mtvec,t0
    la s0,guard
    li s1,0x80010000
    li s2,31
    li s3,77
    li s4,0
    li s5,10
    fence.i
    sd s2,0(s0)
bad_store:
    sd s3,0(s1)
    sd s3,8(s0)
    j fail
second:
    fence.i
    addi s5,s5,1
bad_load:
    ld s5,0(s1)
    sd s3,16(s0)
    j fail
handle:
    csrr t0,mtval
    bne t0,s1,fail
    csrr t0,mcause
    csrr t1,mepc
    bnez s4,loaded
    li t2,7
    bne t0,t2,fail
    la t2,bad_store
    bne t1,t2,fail
    li s4,1
    la t2,second
    csrw mepc,t2
    mret
loaded:
    li t2,5
    bne t0,t2,fail
    la t2,bad_load
    bne t1,t2,fail
    li t2,11
    bne s5,t2,fail
    ld t2,0(s0)
    bne t2,s2,fail
    ld t2,8(s0)
    bnez t2,fail
    ld t2,16(s0)
    bnez t2,fail
    li t0,1
    j stop
fail:
    li t0,3
stop:
    la t1,tohost
    sd t0,0(t1)
1:  j 1b
.section .tohost,"aw"
.balign 8
tohost: .dword 0
fromhost: .dword 0
guard: .dword 0,0,0
"""
parser=ArgumentParser()
parser.add_argument('out',type=Path)
parser.add_argument('sim',type=Path,nargs='+')
args=parser.parse_args()
args.out.mkdir(parents=True,exist_ok=True)
src=args.out/'fault.S'
elf=src.with_suffix('.elf')
ref=src.with_suffix('.ref')
src.write_text(program)
run('clang','--target=riscv64-unknown-elf','-march=rv64gc','-mabi=lp64d','-nostdlib',
    '-fuse-ld=lld',f'-Wl,-T,{FIX / "link.ld"}',src,'-o',elf)
run('spike','--isa=rv64gc','--priv=msu','-m0x80000000:0x10000','--log-commits',f'--log={ref}',elf)
for sim in args.sim:
    for w in (0,5):
        trace=args.out/f'{sim.name}-{w}.trace'
        p=sp.run([sim,'--elf',elf,'--wait',str(w),'--trace',trace,'--cycles','50000',
                  '--deny-word','0x80010000'],text=True,stderr=sp.PIPE,timeout=60)
        print(sim.name,w,p.stderr,flush=True)
        p.check_returncode()
        assert re.findall(r'cause=(\d+) tval=80010000',p.stderr)==['7','5']
        assert re.findall(r'addr=80010000 write=(\d)',p.stderr)==['1','0']
        print('matched',compare(ref,trace))
