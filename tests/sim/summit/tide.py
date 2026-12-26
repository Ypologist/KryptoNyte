#!/usr/bin/env python3
"""Check passing a store with a late address, mandatory reread, and replay."""
from argparse import ArgumentParser
from pathlib import Path
import os
import re
import subprocess as sp
from confluence import build
from regression import run, compare
from relay import PROGRAMS


def require(ok, why):
    if not ok:
        raise ValueError(why)


def program(kind):
    # Each divide makes the older store's address late. Make data disagree
    # on every alias, even after the window has drained and restarted.
    offset = 64 if kind == 'separate' else (1 if kind == 'byte' else 0)
    write = 'sb' if kind == 'byte' else 'sd'
    scale = 8 if kind == 'byte' else 0
    wanted = 'li s5,0' if kind == 'separate' else f'slli s5,s1,{scale}'
    return f"""
.option norvc
.option norelax
.section .text.init,"ax"
.globl _start,tohost,fromhost
_start:
    la s0,data
    li s1,1
    li s2,33
    li s3,7
    li s4,0
    ld t1,0(s0)
    fence rw,rw
loop:
    divu t0,s3,s3
    addi t0,t0,{offset-1}
    add t0,t0,s0
    {write} s1,0(t0)
    ld t2,0(s0)
    # A stale read could otherwise escape through this indexed store.
    andi t3,t2,63
    slli t3,t3,3
    add t3,t3,s0
    sd s1,128(t3)
    {wanted}
    bne t2,s5,fail
    add s4,s4,t2
    addi s1,s1,1
    bltu s1,s2,loop
    fence rw,rw
    ld t0,128(s0)
    li t1,{0 if kind=='alias' else 32}
    bne t0,t1,fail
    li t0,1
    j finish
fail:
    li t0,3
finish:
    la t1,tohost
    sd t0,0(t1)
1:  j 1b
.section .tohost,"aw"
.balign 8
tohost: .dword 0
fromhost: .dword 0
.section .data,"aw"
.balign 64
data: .zero 1024
"""


def reference(out,name):
    code = program(name) if name in ("alias","byte","separate") else PROGRAMS[name]
    elf = build(out,name,code)
    ref = elf.with_suffix('.spike')
    run('spike','--isa=rv64gc','--priv=msu','-m0x80000000:0x10000',
        '--log-commits',f'--log={ref}',elf)
    return elf,ref


def exercise(args,name):
    elf,ref = reference(args.out,name)
    for memory,wait,flags in [('direct',0,['--direct']),('terrace',5,[])]:
        for mode in (0,1):
            key = f'{name}-{memory}-{mode}'
            log,trace = [args.out/(key+s) for s in ('.log','.trace')]
            cmd = [args.sim,'--elf',elf,'--cycles','200000','--trace',trace,'--wait',str(wait),*flags]
            if name=='trained_fault':
                cmd.extend(['--deny-word','0x80010000'])
            env = dict(os.environ,SUMMIT_TIDE=str(mode),SUMMIT_GROVE='2',SUMMIT_WEAVE='1',
                       SUMMIT_FOLD='3',SUMMIT_RELAY=('3' if name in PROGRAMS else '0'))
            for k in ('SUMMIT_DIRECT','SUMMIT_REREAD','TERRACE_GU'):
                env.pop(k,None)
            with log.open('w') as fd:
                sp.run(cmd,check=True,env=env,stdout=fd,stderr=fd,timeout=300)
            n = compare(ref,trace)
            text = log.read_text()
            line, = [s for s in text.splitlines() if s.startswith('tide h=0 ')]
            report = {k:int(v) for k,v in re.findall(r'(\w+)=(\d+)',line)}
            require('exit=1 visible=1' in text and report['enabled']==mode,key)
            if name=='trained_fault':
                require('cause=5 tval=80010000' in text and 'traps=1,0' in text,key)
            if memory=='direct' and name in ('separate','alias','byte'):
                require(report['eligible']>0, (key,line))
                if mode:
                    require(report['started'] and report['probes'], (key,line))
                    if name=='separate':
                        require(report['clean']>0 and report['changed']==0, (key,line))
                    else:
                        require(report['changed']>0, (key,line))
            print(key,n,'matched',line,flush=True)


CASES = ['separate','alias','byte','late_store_alias','trained_fault','false_link','broken_value']
if __name__=='__main__':
    p = ArgumentParser(description=__doc__)
    p.add_argument('sim',type=Path)
    p.add_argument('out',type=Path)
    p.add_argument('--case',choices=CASES)
    args = p.parse_args()
    args.out.mkdir(exist_ok=True,parents=True)
    for test in ([args.case] if args.case else CASES):
        exercise(args,test)
