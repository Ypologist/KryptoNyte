#!/usr/bin/env python3
"""Challenge tentative FP operands with a late store, a narrow write and a partial overlap."""
from argparse import ArgumentParser
import os
from pathlib import Path
import re

from confluence import build, check, execute, run
from regression import compare


def assembly(partial):
    # A delayed integer store changes exactly the bytes that the FP load
    # needs. The result still has to agree when reread from the cache.
    # Saving the narrow value as a double tests the entire NaN box.
    addend=0 if partial else -1
    return f"""
.option norvc
.option norelax
.section .text.init,"ax"
.globl _start,tohost,fromhost
_start:
    li t0,0x6000
    csrs mstatus,t0
    la s0,data
    li s1,1
    li s2,33
    li s3,7
    li s4,-1
    slli s4,s4,32
    ld t0,0(s0)
    fence rw,rw
loop:
    divu t0,s3,s3
    addi t0,t0,{addend}
    add t0,t0,s0
    {'sb' if partial else 'sw'} s1,0(t0)
    flw f0,0(s0)
    fsd f0,64(s0)
    ld t2,64(s0)
    srli t3,t2,{8 if partial else 0}
    andi t3,t3,63
    slli t3,t3,3
    add t3,t3,s0
    sd s1,128(t3)
    slli s5,s1,{8 if partial else 0}
    or s5,s5,s4
    bne t2,s5,fail
    addi s1,s1,1
    bltu s1,s2,loop
    fence rw,rw
    # No iteration is allowed to publish the initial (stale) index 0.
    ld t0,128(s0)
    bnez t0,fail
    # Exercise the FP store-data physical name as a producer as well.
    li s1,32
stream:
    fsw f0,72(s0)
    flw f1,72(s0)
    fsd f1,80(s0)
    ld t0,80(s0)
    bne t0,s5,fail
    addi s1,s1,-1
    bnez s1,stream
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


def stats(text,kind):
    line,=[row for row in text.splitlines() if row.startswith(kind+' h=0 ')]
    return {k:int(n) for k,n in re.findall(r'(\w+)=(\d+)',line)}


def main():
    p=ArgumentParser(description=__doc__)
    p.add_argument('sim',type=Path)
    p.add_argument('out',type=Path)
    p.add_argument('--reference-only',action='store_true')
    args=p.parse_args()
    args.out.mkdir(parents=True)
    for k in list(os.environ):
        if k.startswith(('SUMMIT_','TERRACE_')):
            del os.environ[k]
    os.environ.update(SUMMIT_GROVE='1',SUMMIT_FOLD='3',SUMMIT_WEAVE='1',SUMMIT_LATE='1')
    for part in (False,True):
        name='byte' if part else 'word'
        elf=build(args.out,name,assembly(part))
        ref=elf.with_suffix('.spike')
        run('spike','-m256','--isa=rv64gc','--priv=msu','--log-commits',f'--log={ref}',elf)
        if args.reference_only:
            print(name,'Spike passed')
            continue
        for label,tide,relay,wait,opts in [
                ('ordered',0,0,0,['--direct']),('speculate',1,0,0,['--direct']),
                ('names',0,3,0,['--direct']),('recheck',0,3,5,['--reread'])]:
            tag=name+'-'+label
            os.environ.update(SUMMIT_TIDE=str(tide),SUMMIT_RELAY=str(relay))
            text,_=execute(args.sim,elf,tag,1,wait,*opts)
            n=compare(ref,args.out/(tag+'.trace'))
            check('traps=0,0 exit=1 visible=1' in text,tag)
            f,t,r=(stats(text,k) for k in ('fjord','tide','relay'))
            check(f['loads'] and f['stores'] and t['enabled']==tide and r['policy']==relay,tag)
            if label=='ordered':
                check((f['loads'],f['stores'])==(64,96) and f['forwarded']>0 and not f['replay'],(tag,f))
            if label=='speculate':
                check(t['changed']>0 and f['replay']>0,(tag,t,f))
            if label=='names':
                check(r['mr']>0,(tag,r))
            print(tag,n,f,'changed',t['changed'],'name predictions',r['mr'],flush=True)


if __name__=='__main__':
    main()
