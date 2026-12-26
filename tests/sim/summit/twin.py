#!/usr/bin/env python3
"""Each context exercises f0, three simultaneous FP grants and private flags."""
from argparse import ArgumentParser
import re
from pathlib import Path
from regression import FIX, run
from subprocess import run as capture, PIPE

asm = r"""
.option norvc
.option norelax
.section .text.init,"ax"
.globl _start,tohost,fromhost
_start:
    li t0,0x6000
    csrs mstatus,t0
    addi s0,a0,2
    fcvt.d.l f0,s0
    li s1,3
    fcvt.d.l f1,s1
    fmv.d.x f2,zero
    li s2,0
    csrw fflags,zero
    .rept 256
    fmadd.d f3,f0,f1,f2
    fmsub.d f4,f0,f1,f2
    fmadd.d f5,f1,f0,f2
    addi s2,s2,1
    .endr
    mul t0,s0,s1
    fcvt.l.d t1,f3
    bne t0,t1,fail
    fcvt.l.d t1,f4
    bne t0,t1,fail
    fcvt.l.d t1,f5
    bne t0,t1,fail
    li t0,256
    bne s2,t0,fail
    li t0,0x7ff0000000000000
    fmv.d.x f6,t0
    beqz a0,skip
    fmadd.d f7,f6,f2,f0
skip:
    csrr t2,fflags
    slli t1,a0,4
    bne t2,t1,fail
    la t3,done
    beqz a0,reader
    fence rw,w
    sd s0,0(t3)
park:
    j park
reader:
    ld t4,0(t3)
    beqz t4,reader
    fence r,rw
    bne t4,s1,fail
    csrr t2,fflags
    bnez t2,fail
    li t0,1
    j stop
fail:
    li t0,3
stop:
    la t1,tohost
    sd t0,0(t1)
    j park
.section .tohost,"aw"
.balign 8
tohost: .dword 0
fromhost: .dword 0
done: .dword 0
"""
p = ArgumentParser()
p.add_argument('out',type=Path)
p.add_argument('sim',type=Path)
opt=p.parse_args()
opt.out.mkdir(parents=True,exist_ok=True)
src=opt.out/'twin.S'
src.write_text(asm)
elf=src.with_suffix('.elf')
run('clang','--target=riscv64-unknown-elf','-march=rv64gc','-mabi=lp64d','-nostdlib',
    '-fuse-ld=lld',f'-Wl,-T,{FIX / "link.ld"}',src,'-o',elf)
run('spike','-p2','-m256','--isa=rv64gc','--priv=msu',elf)
ports = ['--harts','2'] if opt.sim.name == 'VConfluence' else ['--latency','8']
for wait in (0,5):
    log = opt.out/f'twin-{wait}.log'
    result = capture([opt.sim,'--elf',elf,'--cycles','100000',*ports,'--wait',str(wait),
                      '--trace',log.with_suffix('.trace')],text=True,stderr=PIPE,timeout=120)
    log.write_text(result.stderr)
    print(result.stderr)
    result.check_returncode()
    assert 'traps=0,0 ' in result.stderr
    stats={k:int(v) for k,v in re.findall(r'(\w+)=(\d+)',result.stderr)}
    assert stats['fpMixed'] and stats['fpFull']
    if wait or opt.sim.name != 'VConfluence':
        assert stats['stalls']
