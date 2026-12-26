#!/usr/bin/env python3
"""Check the exact architectural prefix at an asynchronous timer interrupt."""
from argparse import ArgumentParser
from pathlib import Path
import re
import subprocess as sp
from regression import FIX, run

# The saved PC encodes how many increments and stores should have retired.
# A timer is asynchronous. Compare the interrupted prefix, not Spike's clock.
CODE = """
.option norvc
.option norelax
.section .text.init,"ax"
.globl _start, tohost, fromhost, pairs, finish
_start:
    la s0, shared
    li s1, 0
    li s2, 0
    la t1, handler
    csrw mtvec, t1
    li t0, 0x2004000
    li t1, 0x200bff8
    ld t2, 0(t1)
    addi t2, t2, 256
    sd t2, 0(t0)
    li t1, 128
    csrw mie, t1
    csrsi mstatus, 8
pairs:
    .rept 768
    addi s1,s1,1
    sd s1,0(s0)
    .endr
finish:
    csrci mstatus,8
    li t1,1
    bne s2,t1,error
    li t1,768
    bne s1,t1,error
    ld t2,0(s0)
    bne t1,t2,error
    li a0,1
    j publish
handler:
    csrr t1,mcause
    li t2,0x8000000000000007
    bne t1,t2,error
    li t1,-1
    sd t1,0(t0)
    csrr t1,mepc
    la t2,pairs
    sub t1,t1,t2
    srli t1,t1,2
    beqz t1,error
    li t2,1536
    bgeu t1,t2,error
    srli t2,t1,1
    ld t3,0(s0)
    bne t2,t3,error
    addi t1,t1,1
    srli t1,t1,1
    bne t1,s1,error
    addi s2,s2,1
    mret
error:
    li a0,3
publish:
    la t1,tohost
    sd a0,0(t1)
park: j park
.section .tohost,"aw"
.balign 8
tohost: .dword 0
fromhost: .dword 0
.section .data,"aw"
.balign 64
shared: .dword 0
"""


def check(test, message):
    if not test:
        raise RuntimeError(message)


def main():
    p=ArgumentParser()
    p.add_argument("sim",type=Path)
    p.add_argument("out",type=Path)
    args=p.parse_args()
    args.out.mkdir(exist_ok=True,parents=True)
    src=args.out/"interrupt.S"
    elf=args.out/"interrupt.elf"
    src.write_text(CODE)
    run('clang','--target=riscv64-unknown-elf','-march=rv64gc','-mabi=lp64d',
        '-nostdlib','-fuse-ld=lld',f'-Wl,-T,{FIX / "link.ld"}',src,'-o',elf)
    symbols=sp.check_output(['riscv64-unknown-elf-nm',elf],text=True)
    def addr(name):
        return int(re.search(r'^(\w+) \w '+name+r'$',symbols,re.M)[1],16)
    start,end=addr('pairs'),addr('finish')
    check(end-start==6144, 'uncompressed test length')
    for delay in (0,5):
        prefix=args.out/f'wait{delay}'
        trace=prefix.with_suffix('.txt')
        log=prefix.with_suffix('.log')
        with log.open('w') as fd:
            sp.run([args.sim,'--harts','1','--elf',elf,'--wait',str(delay),'--cycles','200000',
                    '--trace',trace],stdout=fd,stderr=fd,check=True,timeout=240)
        text=log.read_text()
        traps=re.findall(r'^trap .*pc=([a-f0-9]+) cause=([a-f0-9]+) tval=([a-f0-9]+)',text,re.M)
        check(len(traps)==1 and traps[0][1:]==('8000000000000007','0'),'trap count, cause and address')
        pc=int(traps[0][0],16)
        events=[s.split() for s in trace.read_text().splitlines()]
        pcs=[int(s[3],16) for s in events]
        check([a for a in pcs if start<=a<end]==list(range(start,end,4)),'lost or repeated retirement')
        i=pcs.index(pc)
        check(start<pc<end and int(events[i-1][4],16)==0x30200073,'mret did not resume at mepc')
        print('wait',delay,'mepc',hex(pc),'prefix',(pc-start)//4,'retired pairs',768)


if __name__=='__main__':
    main()
