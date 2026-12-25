#!/usr/bin/env python3
"""Equal work on two harts. Verify every lane, both stores and a local trap."""
from argparse import ArgumentParser
from pathlib import Path
from regression import FIX, run
import re
import subprocess

PROGRAM = r"""
.option norvc
.section .text.init,"ax"
.global _start,tohost,fromhost
_start:
    la t0,handler
    csrw mtvec,t0
    la s0,region
    li t0,STRIDE
    mul t0,t0,a0
    add s0,s0,t0
    addi s1,a0,7
    sd s1,0(s0)
    sd s1,8(s0)
    sd s1,16(s0)
    sd s1,24(s0)
    li s2,0
    li s3,0
    li s4,0
    li s5,0
    .rept 512
    addi s2,s2,1
    addi s3,s3,1
    addi s4,s4,1
    addi s5,s5,1
    .endr
    li t0,512
    CHECK_ALU
    .rept 128
    ld s2,0(s0)
    ld s3,8(s0)
    ld s4,16(s0)
    ld s5,24(s0)
    .endr
    mv t0,s1
    CHECK_ALU
    .rept 64
    sd s1,0(s0)
    sd s1,8(s0)
    sd s1,16(s0)
    sd s1,24(s0)
    .endr
    li s6,0
    beqz a0,compute
    sd s1,32(s0)
fault:
    sd s1,1(s0)
    sd zero,32(s0)
    j fail
handler:
    csrr t0,mcause
    li t1,6
    bne t0,t1,fail
    csrr t0,mepc
    la t1,fault
    bne t0,t1,fail
    csrr t0,mtval
    addi t1,s0,1
    bne t0,t1,fail
    ld t0,32(s0)
    bne t0,s1,fail
    li s6,1
    la t0,compute
    csrw mepc,t0
    mret
compute:
    bne s6,a0,fail
    .rept 64
    mul s2,s1,s1
    mul s3,s1,s1
    mul s4,s1,s1
    mul s5,s1,s1
    .endr
    li t0,49
    beqz a0,check
    li t0,64
check:
    CHECK_ALU
    la t1,status
    slli t2,a0,3
    add t2,t2,t1
    fence rw,w
    sd s2,0(t2)
    bnez a0,park
wait:
    ld t2,8(t1)
    beqz t2,wait
    fence r,r
    li t3,64
    bne t2,t3,fail
    ld t2,0(t1)
    li t3,49
    bne t2,t3,fail
    li t0,1
    j stop
fail:
    li t0,3
stop:
    la t1,tohost
    sd t0,0(t1)
park:
    j park
.section .tohost,"aw"
.balign 8
tohost: .dword 0
fromhost: .dword 0
.section .bss,"aw",@nobits
.balign 64
region: .zero 8192
status: .zero 16
"""
# Keep every error branch in range regardless of code size.
CHECK = "\n".join(f"    beq s{i},t0,1f\n    j fail\n1:" for i in range(2,6))
p=ArgumentParser()
p.add_argument('sim',type=Path)
p.add_argument('out',type=Path)
opt=p.parse_args()
opt.out.mkdir(parents=True,exist_ok=True)
contention = {}
for stride in (4096,4128):
    src=opt.out / f'pair{stride}.S'
    elf=src.with_suffix('.elf')
    src.write_text(PROGRAM.replace('STRIDE',str(stride)).replace('CHECK_ALU',CHECK))
    run('clang','--target=riscv64-unknown-elf','-march=rv64gc','-mabi=lp64d',
        '-nostdlib','-fuse-ld=lld',f'-Wl,-T,{FIX / "link.ld"}',src,'-o',elf)
    run('spike','-m256','-p2','--isa=rv64gc','--priv=msu',elf)
    for wait,lat in ((0,1),(0,8),(5,8)):
        trace=opt.out/f'{stride}-{wait}-{lat}.trace'
        args=[opt.sim,'--elf',elf,'--cycles','100000','--trace',trace,'--latency',str(lat),'--wait',str(wait)]
        result=subprocess.run(args,stdout=subprocess.PIPE,stderr=subprocess.STDOUT,text=True,timeout=45)
        print(stride,wait,lat,result.stdout,flush=True)
        result.check_returncode()
        assert 'traps=0,1 ' in result.stdout
        if wait==0:
            assert int(re.search(r'all8=(\d+)',result.stdout)[1])>0
        assert int(re.search(r'mixed=(\d+)',result.stdout)[1])>0
        stats={k:int(v) for k,v in re.findall(r'(\w+)=(\d+)',result.stdout)}
        if lat==8:
            assert stats['stalls'] and stats['forward'] and stats['mshr']>1
            contention[stride,wait]=stats['contended']
for wait in (0,5):
    assert contention[4096,wait]>contention[4128,wait]
