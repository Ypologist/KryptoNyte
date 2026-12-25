#!/usr/bin/env python3
"""Warm a code line, patch twice via the write-through buffer, invalidate locally."""
from argparse import ArgumentParser
from pathlib import Path
import re
import subprocess
from regression import FIX, compare, run

PROGRAM = r"""
.option norvc
.option norelax
.section .text.init,"ax"
.global _start,tohost,fromhost
_start:
    la s0,code
    jalr ra,0(s0)
    li s1,1
    bne a0,s1,fail
    li t1,0x00700513
    sw t1,0(s0)
    fence.i
    jalr ra,0(s0)
    li s1,7
    bne a0,s1,fail
    li t1,0x01100513
    sw t1,0(s0)
    fence.i
    jalr ra,0(s0)
    li s1,17
    bne a0,s1,fail
    li t0,1
    j stop
fail:
    li t0,3
stop:
    la t1,tohost
    sd t0,0(t1)
1:  j 1b
.balign 64
code:
    addi a0,zero,1
    ret
.section .tohost,"aw"
.balign 8
tohost: .dword 0
fromhost: .dword 0
"""
p=ArgumentParser()
p.add_argument('out',type=Path)
p.add_argument('sim',type=Path,nargs='+')
opt=p.parse_args()
opt.out.mkdir(exist_ok=True,parents=True)
src=opt.out/'patch.S'
src.write_text(PROGRAM)
elf=src.with_suffix('.elf')
ref=src.with_suffix('.ref')
run('clang','--target=riscv64-unknown-elf','-march=rv64gc','-mabi=lp64d','-nostdlib',
    '-fuse-ld=lld',f'-Wl,-T,{FIX / "link.ld"}',src,'-o',elf)
run('spike','--isa=rv64gc','--priv=msu','-m256','--log-commits',f'--log={ref}',elf)
for sim in opt.sim:
    for wait in (0,5):
        trace=opt.out/f'{sim.name}-{wait}.trace'
        result=subprocess.run([sim,'--elf',elf,'--harts','1','--wait',str(wait),'--latency','23',
                         '--trace',trace,'--cycles','60000'],stderr=subprocess.PIPE,text=True,timeout=90)
        print(sim.name,wait,result.stderr,flush=True)
        result.check_returncode()
        assert int(re.search(r'icFills=(\d+)',result.stderr)[1])>=3
        print('matched',compare(ref,trace))
