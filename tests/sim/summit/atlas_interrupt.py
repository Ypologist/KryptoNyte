#!/usr/bin/env python3
"""Check a timer cutting a translated store stream against its exact visible prefix."""
from argparse import ArgumentParser
import os
from pathlib import Path
import re
import subprocess as sp
from atlas import require
from confluence import build

BLOCKS=384
GUEST="""
.option norvc
.option norelax
.section .text.init,"ax"
.globl _start, tohost, fromhost, body, end_body
_start:
    li t0,-1
    csrw pmpaddr0,t0
    li t0,31
    csrw pmpcfg0,t0
    la t0,handler
    csrw mtvec,t0
    la t0,root
    li t1,0xc7
    sd t1,0(t0)
    li t1,0x200000c7
    sd t1,8(t0)
    li t1,0x200000cf
    sd t1,16(t0)
    srli t0,t0,12
    li t1,0x8000000000000000
    or t0,t0,t1
    csrw satp,t0
    sfence.vma
    la s4,shared
    li t0,0x40000000
    sub s0,s4,t0
    li s1,0
    li s2,0
    li s3,0
    li t1,128
    csrw mie,t1
    li t0,0x800
    csrw mstatus,t0
    la t0,start_s
    csrw mepc,t0
    mret
start_s:
    sd zero,0(s0)
    li t0,0x2004000
    li t1,0x200bff8
    ld t2,0(t1)
    addi t2,t2,DELAY
    sd t2,0(t0)
body:
    .rept BLOCKS
    addi s1,s1,1
    sd s1,0(s0)
    addi s3,s3,1
    .endr
end_body:
    li t1,1
    bne s2,t1,error
    li t1,BLOCKS
    bne s1,t1,error
    bne s3,t1,error
    ld t2,0(s0)
    bne t1,t2,error
    li a0,1
    j publish
handler:
    mv t4,s1
    ld t5,0(s4)
    mv t6,s3
    csrr a1,mepc
    li t1,-1
    sd t1,0(t0)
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
.balign 4096
root: .zero 4096
shared: .dword 0
"""


def test(sim,out,delay,wait,direct):
    key=f"alias-{delay}-{wait}"
    elf=build(out,key,GUEST.replace('DELAY',str(delay)).replace('BLOCKS',str(BLOCKS)))
    symbols=sp.check_output(['riscv64-unknown-elf-nm',elf],text=True)
    def symbol(k):
        return int(re.search(r'^(\w+) T '+k+'$',symbols,re.M)[1],16)
    start,stop=symbol('body'),symbol('end_body')
    require(stop-start==BLOCKS*12,key)
    log=elf.with_suffix('.log')
    trace=elf.with_suffix('.trace')
    env={k:v for k,v in os.environ.items() if not k.startswith(('SUMMIT_','TERRACE_'))}
    env.update(SUMMIT_GROVE='1',SUMMIT_FOLD='3',SUMMIT_WEAVE='1',SUMMIT_TIDE='1',
               SUMMIT_RELAY='2',SUMMIT_BROOK='0' if direct else '3')
    with log.open('w') as f:
        sp.run([sim,'--elf',elf,'--wait',str(wait),'--cycles','200000','--trace',trace,
                *(['--direct'] if direct else [])],env=env,stdout=f,stderr=f,check=True,timeout=300)
    text=log.read_text()
    require('exit=1 visible=1' in text and 'traps=1,0' in text,key)
    trap,=re.findall(r'^trap h0 cycle=\d+ pc=(\w+) cause=8000000000000007 tval=0$',text,re.M)
    pc=int(trap,16)
    require(start<pc<stop and not (pc-start)%4,(key,trap))
    n=(pc-start)//4
    rows=[r.split() for r in trace.read_text().splitlines()]
    active=[r for r in rows if start<=int(r[3],16)<stop]
    require(all(r[2]=='1' for r in active) and
            [int(r[3],16) for r in active]==list(range(start,stop,4)),key)
    ix=rows.index(active[n])
    require(int(rows[ix-1][4],16)==0x30200073,key)
    # The reset stub also writes a1. Attribute values only to the
    # intervening machine handler, bracketed by consecutive guest PCs.
    handler=rows[rows.index(active[n-1])+1:ix]
    require(len(handler)==8 and all(r[2]=='3' for r in handler),key)
    expected={'x29':(n+2)//3,'x30':(n+1)//3,'x31':n//3,'x11':pc}
    for rd,value in expected.items():
        require([int(r[6],16) for r in handler if r[5]==rd]==[value],(key,rd,value))
    stats,=[r for r in text.splitlines() if r.startswith('atlas h=0 ')]
    counts=dict(re.findall(r'(\w+)=(\d+)',stats))
    require(int(counts['writes'])>BLOCKS//2 and int(counts['peakS'])>1,stats)
    print(key,trap,n,'visible',expected['x30'],stats,flush=True)


if __name__=='__main__':
    p=ArgumentParser(description=__doc__)
    p.add_argument('sim',type=Path)
    p.add_argument('out',type=Path)
    a=p.parse_args()
    a.out.mkdir(parents=True,exist_ok=True)
    for delay,wait,direct in [(256,0,True),(256,5,False)]:
        test(a.sim,a.out,delay,wait,direct)
