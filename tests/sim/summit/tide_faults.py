#!/usr/bin/env python3
"""Check store bypass, fault on revalidation, precise rollback and device exclusion."""
from argparse import ArgumentParser
import os
from pathlib import Path
import re
import subprocess as sp
from confluence import build
from regression import run, compare
from tide import require

START = """
.option norvc
.option norelax
.section .text.init,"ax"
.globl _start,tohost,fromhost
_start:
    la t0,handler
    csrw mtvec,t0
    la s0,data
    li s1,57
    li s2,7
    li s3,0x80010000
    li s4,73
    li s5,0
    ld t0,0(s0)
    fence rw,rw
"""
STORE = """
    divu t0,s2,s2
    divu t0,t0,t0
    divu t0,t0,t0
    divu t0,t0,t0
    addi t0,t0,-1
    add t0,s0,t0
    sd s1,0(t0)
"""
END = """
fail:
    li a0,3
    j finish
pass:
    li a0,1
finish:
    la t1,tohost
    sd a0,0(t1)
1:  j 1b
.section .tohost,"aw"
.balign 8
tohost: .dword 0
fromhost: .dword 0
.section .data,"aw"
.balign 64
data: .zero 64
"""
REVOKE = START+STORE+"""
faulting:
    ld s4,0(s3)
    sd s1,8(s0)
    j fail
handler:
    csrr t0,mcause
    li t1,5
    bne t0,t1,fail
    csrr t0,mepc
    la t1,faulting
    bne t0,t1,fail
    csrr t0,mtval
    bne t0,s3,fail
    li t0,73
    bne t0,s4,fail
    ld t0,0(s0)
    bne t0,s1,fail
    ld t0,8(s0)
    bnez t0,fail
    j pass
"""+END

DEVICE = START+"""
    li s3,0x2000000
"""+STORE+"""
    lw s4,0(s3)
    fence rw,rw
    bnez s4,fail
    ld t0,0(s0)
    bne s1,t0,fail
    j pass
handler:
"""+END

SQUASH = START+"""
    # Hold the branch unresolved until a younger probe completes.
    # The second divide keeps the store address unknown even longer.
    divu t1,s2,s2
    bnez t1,right
"""+STORE+"""
    ld s4,32(s0)
    sd s2,8(s0)
    j fail
right:
    fence rw,rw
    li t1,73
    bne s4,t1,fail
    ld t0,0(s0)
    bnez t0,fail
    ld t0,8(s0)
    bnez t0,fail
    j pass
handler:
"""+END


def exercise(sim, out, name, program):
    elf = build(out, name, program)
    ref = elf.with_suffix('.spike')
    run('spike','-m0x80000000:0x10000','--isa=rv64gc','--priv=msu',
        '--log-commits',f'--log={ref}',elf)
    for path, wait, flags in [('ram',0,['--direct']),('cache',5,[])]:
        key = f'{name}-{path}'
        log = out/(key+'.log')
        trace = out/(key+'.trace')
        cmd = [sim,'--elf',elf,'--cycles','120000','--wait',str(wait),'--trace',trace,*flags]
        if name=='deny':
            cmd += ['--revoke-after-read','0x80010000']
        env = dict(os.environ,SUMMIT_TIDE='1',SUMMIT_REPLAY_LOG='1',SUMMIT_GROVE='1',
                   SUMMIT_WEAVE='1',SUMMIT_FOLD='0',SUMMIT_RELAY='0')
        for k in ('SUMMIT_DIRECT','SUMMIT_REREAD','TERRACE_GU'):
            env.pop(k,None)
        # The RAM control has no L1D. Keep the selected Brook setting
        # for the cache trial while explicitly disabling it on direct RAM.
        if '--direct' in flags:
            env['SUMMIT_BROOK']='0'
        with log.open('w') as f:
            sp.run(cmd,stdout=f,stderr=f,env=env,check=True,timeout=180)
        n = compare(ref,trace)
        text = log.read_text()
        line, = [x for x in text.splitlines() if x.startswith('tide h=0 ')]
        stats = {k:int(v) for k,v in re.findall(r'(\w+)=(\d+)',line)}
        require('exit=1 visible=1' in text and stats['enabled']==1,key)
        if name=='deny':
            require(stats['started']==stats['faults']==1 and stats['probes']>=1
                    and stats['changed']==stats['clean']==stats['abandoned']==0,key)
            revokes=re.findall(r'^revoked h=0 cycle=(\d+) word=80010000$',text,re.M)
            early=re.findall(r'^early h0 cycle=(\d+) addr=80010000 ',text,re.M)
            replay=re.findall(r'^replay cycle=(\d+) slot=\d+ addr=80010000 write=0$',text,re.M)
            traps=re.findall(r'^trap h0 cycle=(\d+) pc=\w+ cause=5 tval=80010000$',text,re.M)
            require(len(revokes)==len(early)==len(replay)==len(traps)==1 and revokes==early,key)
            require(int(early[0])<int(replay[0])<int(traps[0]) and 'traps=1,0' in text,key)
        elif name=='device':
            require('traps=0,0' in text and stats['started']==stats['probes']==0,key)
            require(len(re.findall(r'^read h0 cycle=\d+ addr=2000000 value=0$',text,re.M))==1
                    and not re.search(r'^early h0 .*addr=2000000 ',text,re.M),key)
        else:
            require('traps=0,0' in text and stats['started']==stats['abandoned']==1 and
                    stats['waiting']>0 and stats['probes']==stats['faults']==0,key)
        print(key,n,line,flush=True)


if __name__=='__main__':
    p=ArgumentParser(description=__doc__)
    p.add_argument('sim',type=Path)
    p.add_argument('out',type=Path)
    args=p.parse_args()
    args.out.mkdir(parents=True,exist_ok=True)
    for name,code in [('deny',REVOKE),('device',DEVICE),('squash',SQUASH)]:
        exercise(args.sim,args.out,name,code)
