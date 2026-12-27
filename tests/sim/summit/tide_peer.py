#!/usr/bin/env python3
"""Force an intervening peer write while a load still owes validation."""
from argparse import ArgumentParser
from pathlib import Path
import os
import re
import subprocess as sp
from confluence import build
from regression import run
from tide import require

# Spike may serialize the entire reader first. Either result is legal
# without synchronization. The RTL test below checks a specific order.
SOURCE = """
.option norvc
.option norelax
.section .text.init,"ax"
.globl _start, tohost, fromhost
_start:
    la s0,shared
    li s1,12345
    li s2,3
    ld t5,32(s0)
    fence rw,rw
    bnez a0,writer
    div s3,s1,s2
    div s3,s3,s2
    divu s4,s3,s3
    divu s4,s4,s4
    add s4,s4,s0
    sd s3,15(s4)
reader_load:
    ld t2,0(s0)
    addi t3,t2,1
reader_store:
    sd t3,8(s0)
    fence rw,rw
    ld t4,8(s0)
    bne t4,t3,error
    li t0,1
    j publish
error:
    li t0,3
publish:
    la t1,tohost
    sd t0,0(t1)
park: j park
writer:
    li t5,64
    .rept 8
    addi t5,t5,1
    .endr
writer_store:
    sd t5,0(s0)
    div s3,s1,s2
    divu s4,s3,s3
    add s4,s4,s0
    sd s3,23(s4)
writer_load:
    ld t6,32(s0)
    bnez t6,error
    j park
.section .tohost,"aw"
.balign 8
tohost: .dword 0
fromhost: .dword 0
.section .data,"aw"
.balign 64
shared: .zero 64
"""


def test(sim,out):
    elf=build(out,'peer',SOURCE)
    run('spike','-p2','-m256','--isa=rv64gc','--priv=msu',elf)
    sym=sp.check_output(['riscv64-unknown-elf-nm',elf],text=True)
    def pc(name):
        return int(re.search(r'^(\w+) \w '+name+r'$',sym,re.M)[1],16)
    for path,wait,flags in [('ram',0,['--direct']),('cache',5,[])]:
        log,trace=out/(path+'.log'),out/(path+'.trace')
        env=dict(os.environ,SUMMIT_TIDE='1',SUMMIT_GROVE='1',SUMMIT_RELAY='0',
                 SUMMIT_FOLD='0',SUMMIT_WEAVE='1',SUMMIT_REPLAY_LOG='1')
        for k in ('SUMMIT_DIRECT','SUMMIT_REREAD','TERRACE_GU'):
            env.pop(k,None)
        # The RAM control has no L1D. Keep the selected Brook setting
        # for the cache trial while explicitly disabling it on direct RAM.
        if '--direct' in flags:
            env['SUMMIT_BROOK']='0'
        with log.open('w') as f:
            sp.run([sim,'--harts','2','--elf',elf,'--cycles','100000','--wait',str(wait),
                    '--trace',trace,*flags],env=env,stdout=f,stderr=f,check=True,timeout=180)
        text=log.read_text()
        require('exit=1 visible=1' in text and 'traps=0,0' in text,path)
        commits=[row.split() for row in trace.read_text().splitlines()]
        def event(h,name):
            address=pc(name)
            found=[r for r in commits if int(r[1])==h and int(r[3],16)==address]
            require(len(found)==1,(path,name,len(found)))
            return found[0]
        early=re.findall(f"^early h0 cycle=(\\d+) addr={pc('shared'):x} value=0$",text,re.M)
        require(len(early)==1,(path,early))
        writer=event(1,'writer_store')
        own=event(1,'writer_load')
        result=event(0,'reader_load')
        update=event(0,'reader_store')
        reads=re.findall(f"^read h0 cycle=(\\d+) addr={pc('shared'):x} value=48$",text,re.M)
        require(reads==[result[0]] and result[5]=='x7' and int(result[6],16)==72,path)
        require(own[5]=='x31' and int(own[6],16)==0,path)
        steps=[int(x) for x in re.findall(r'^step h0 cycle=(\d+)$',text,re.M)]
        order=[int(early[0]),int(writer[0]),int(own[0]),int(result[0]),int(update[0])]
        require(all(a<b for a,b in zip(order,order[1:]))
                and any(order[1]<t<order[3] for t in steps),(path,order,steps))
        require(re.search(r'^shared .* mixed=[1-9]\d* ',text,re.M),path)
        for h in (0,1):
            line,=[s for s in text.splitlines() if s.startswith(f'tide h={h} ')]
            r={k:int(v) for k,v in re.findall(r'(\w+)=(\d+)',line)}
            require(r['enabled']==1 and r['eligible']>0 and r['started']==1 and r['waiting']>0,line)
            if h==0:
                # The snoop can cancel the old value without a second
                # speculative check. The precise replay must see the peer.
                require(r['abandoned']==1 and r['probes']==r['clean']==0,line)
            else:
                require(r['probes']>=1 and r['clean']==1 and r['abandoned']==0,line)
        print(path,order,'peer write, replay and dependent store checked')


if __name__=='__main__':
    p=ArgumentParser(description=__doc__)
    p.add_argument('sim',type=Path)
    p.add_argument('out',type=Path)
    args=p.parse_args()
    args.out.mkdir(parents=True,exist_ok=True)
    test(args.sim,args.out)
