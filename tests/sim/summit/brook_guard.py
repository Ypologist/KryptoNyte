#!/usr/bin/env python3
"""Validate device-line rejection and returned wrong-path loads on Brook10."""
from argparse import ArgumentParser
from pathlib import Path
import os
import re
import subprocess as sp
from brook import spike_reference
from regression import compare

N=20


def require(v,msg):
    if not v:
        raise ValueError(msg)


def guest(block,wrong):
    # Each link resides one word inside a line. Extrapolation from the
    # last link reaches the second word of a line, never the tohost word.
    body=''.join(f'    .dword links+{(i+1)*64}\n    .space 56\n' for i in range(N-1))
    wait='' if not wrong else """
    li a0,-1
    li a1,3
    .rept 40
    divu a0,a0,a1
    .endr
    bnez a0,exit_ok
"""
    return f"""
.option norvc
.section .text.init,"ax"
.globl _start,tohost,fromhost
_start:
    la t0,links
    li t1,0
    {wait}
walk:
    ld t0,0(t0)
    addi t1,t1,1
    bnez t0,walk
exit_ok:
    li t2,{0 if wrong else N}
    li a0,3
    bne t1,t2,done
    li a0,1
done:
    la t0,tohost
    sd a0,0(t0)
1:  j 1b
.section .tohost,"aw"
.balign 4096
    .space 8
links:
{body}
    .dword 0
    .space 48
    .space {0 if block else 128}
tohost: .dword 0
fromhost: .dword 0
"""


def test(sim,out):
    results={}
    for name,block,wrong in (('free',False,False),('device',True,False),('cancel',False,True)):
        elf,ref=spike_reference(out,name,guest(block,wrong))
        symbols=sp.check_output(['riscv64-unknown-elf-nm',elf],text=True)
        def sym(label):
            return int(re.search(r'^([0-9a-f]+) \w '+label+'$',symbols,re.M)[1],16)
        first=sym('links')
        target=first+N*64
        require((target//64==sym('tohost')//64)==block and target%64==8,'line')
        require(first//4096==target//4096,'unexpected page guard')
        for delay in (0,5):
            key=f'{name}-{delay}'
            log=out/(key+'.log')
            trace=out/(key+'.trace')
            env={k:v for k,v in os.environ.items() if not k.startswith(('SUMMIT_','TERRACE_'))}
            env.update(SUMMIT_BROOK='1',SUMMIT_GROVE='1',SUMMIT_REPLAY_LOG='1')
            with log.open('w') as f:
                sp.run([sim,'--elf',elf,'--wait',str(delay),'--trace',trace,'--cycles','200000'],
                       check=True,env=env,stdout=f,stderr=f,timeout=300)
            n=compare(ref,trace)
            text=log.read_text()
            require('exit=1 visible=1' in text and 'traps=0,0' in text,key)
            require('brook h=1 guard=0 overlap=0 lost=0' in text,key)
            offers=int(re.search(r'^brook policy=1 kind=stride offers=(\d+)',text,re.M)[1])
            guarded=int(re.search(r'^brook h=0 guard=(\d+)',text,re.M)[1])
            early=[int(s,16) for s in re.findall(r'^early h0 cycle=\d+ addr=(\w+) ',text,re.M)]
            early=[x for x in early if first<=x<target]
            pc=sym('walk')
            visible=sum(int(x.split()[3],16)==pc for x in trace.read_text().splitlines())
            # Twenty returned loads exercise the response side even on the
            # canceled path. The canceled stream supplies no training credit.
            require(early==list(range(first,target,64)),(key,early))
            require(visible==(0 if wrong else N),(key,visible))
            require(guarded==int(block),(key,guarded))
            if wrong:
                require(offers==0,(key,offers))
            else:
                require(offers>0,(key,offers))
            print(key,n,len(early),visible,offers,guarded,flush=True)
            results[name,delay]=offers
    for delay in (0,5):
        require(results['free',delay]==results['device',delay]+1,results)


if __name__=='__main__':
    parser=ArgumentParser(description=__doc__)
    parser.add_argument('sim',type=Path)
    parser.add_argument('out',type=Path)
    args=parser.parse_args()
    args.out.mkdir(parents=True,exist_ok=True)
    test(args.sim,args.out)
