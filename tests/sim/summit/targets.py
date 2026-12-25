#!/usr/bin/env python3
"""Paired taken transfers, target dependencies, and a split last halfword."""
from pathlib import Path
from argparse import ArgumentParser
from regression import run, FIX
import re
import subprocess as sp

asm = """
.option norvc
.option norelax
.section .text.init,"ax"
.global _start,tohost,fromhost
_start:
    li s1,0
    la s0,guard
    li s2,99
    .rept 4
    nop
    .endr
    .rept 256
    jal x1,1f
    sd s2,0(s0)
1:  jal x5,2f
    sd s2,0(s0)
2:  addi s1,s1,1
    .rept 7
    nop
    .endr
    .endr
    fence.i
    # The fence restarts the packet at this jump. Skip 24+2 bytes.
    jal x0,3f
    .rept 6
    sd s2,0(s0)
    .endr
    .2byte 1  # padding, never executed
3:  addi s1,s1,1
    fence.i
    jal x5,4f
    sd s2,0(s0)
4:  jalr x0,8(x5)
    addi s1,s1,1
    li t1,258
    bne s1,t1,fail
    ld t1,0(s0)
    bnez t1,fail
    li t0,1
    j stop
fail:
    li t0,3
stop:
    la t1,tohost
    sd t0,0(t1)
5:  j 5b
.section .tohost,"aw"
.balign 8
tohost: .dword 0
fromhost: .dword 0
guard: .dword 0
"""
p = ArgumentParser()
p.add_argument('out',type=Path)
p.add_argument('flight',type=Path)
p.add_argument('paired',type=Path)
opt=p.parse_args()
opt.out.mkdir(parents=True,exist_ok=True)
src=opt.out/'targets.S'
src.write_text(asm)
elf=src.with_suffix('.elf')
ref=src.with_suffix('.ref')
run('clang','--target=riscv64-unknown-elf','-march=rv64gc','-mabi=lp64d','-nostdlib',
    '-fuse-ld=lld',f'-Wl,-T,{FIX / "link.ld"}',src,'-o',elf)
run('spike','--isa=rv64gc','--priv=msu','-m256','--log-commits',f'--log={ref}',elf)
# Check the linked execution, including the high halfword outside the first
# packet. A fetch begins at the PC after FENCE.I, not at a line boundary.
stream = [(int(line.split()[3],16),int(line.split()[4][1:-1],16))
          for line in ref.read_text().splitlines() if line.startswith('core ')]
jump = next(i for i,(_,word) in enumerate(stream) if word==0x01e0006f)
start = stream[jump][0]
assert stream[jump-1]==(start-4,0x100f)
assert stream[jump+1]==(start+30,0x00148493)
print(f'packet {start:#x}, split addi {start+30:#x}')
for sim in (opt.flight,opt.paired):
    for wait in (0,5):
        log = opt.out/f'{sim.name}-{wait}.log'
        with log.open('w') as f:
            sp.run([sim,'--elf',elf,'--cycles','100000','--spike',ref,'--wait',str(wait)],
                   stderr=f,check=True,timeout=90)
        stats = {k:int(n) for k,n in re.findall(r'(\w+)=(\d+)',log.read_text())}
        assert stats['traps']==0 and stats['matched']==stats['retired']
        if sim==opt.paired:
            assert stats['paired'] >= 256
        print(sim.name,wait,stats['cycles'],stats['matched'],stats.get('paired',0))
