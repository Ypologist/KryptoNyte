#!/usr/bin/env python3
"""Compare registered route hints and the live control against identical Spike jobs."""
from argparse import ArgumentParser
from pathlib import Path
import os
import re

from confluence import build, program, check, run, golden, intervals, execute, MIX
from reach import TURNS, DRAIN, bins

# One JALR alternates its target. A stale second address can point at
# an old callee or into a guard instruction. Neither may enter the
# committed sequence. Use per-hart guard words, then publish normally.
SWITCH = r'''
    la s5,state
    slli t1,a0,4
    add s5,s5,t1
    li s1,0
    li s2,0
    li s3,0
    li s4,96
    .option rvc
loop:
    la t0,left
    andi t1,s3,1
    beqz t1,call
    la t0,right
call:
    jalr ra,0(t0)
    addi s3,s3,1
    bne s3,s4,loop
    j done
    sd s10,0(s5)
left:
    addi s1,s1,1
    ret
    sd s10,0(s5)
right:
    addi s2,s2,1
    ret
    sd s10,0(s5)
done:
    .option norvc
    ld t0,0(s5)
    bnez t0,fail
    li t1,48
    bne s1,t1,fail
    bne s2,t1,fail
'''


def measure(text, hart, enabled):
    row, = [x for x in text.splitlines() if x.startswith(f'ahead h={hart} ')]
    stats = {k:int(v) for k,v in re.findall(r'(\w+)=(\d+)',row)}
    check(stats.pop('mode')==enabled and stats.pop('h')==hart,row)
    check(stats['enqueued']==stats['accepted']+stats['live']+stats['dropped'],row)
    check(stats['hits']<=stats['accepted'] and stats['repaired']<=stats['accepted'],row)
    check(enabled==2 or not stats['fallback'],row)
    if enabled==2:
        check(stats['peak']<=4 and stats['fallback']+stats['accepted']>0,row)
    elif enabled==1:
        check(0<stats['peak']<=4 and stats['bubbles'] and stats['accepted'],row)
    else:
        check(not any(stats.values()),row)
    return stats


def probe(args, name, body, n):
    elf = build(args.out,name,program(body,n))
    ref = elf.with_suffix('.spike')
    run('spike',f'-p{n}','-m256','--isa=rv64gc','--priv=msu','--log-commits',f'--log={ref}',elf)
    reference = intervals(golden(ref),elf,n)
    for service, delay, options in [('direct',0,['--direct']),('terrace',5,[])]:
        for enabled in (0,1,2):
            os.environ['SUMMIT_AHEAD']=str(enabled)
            key=f'{name}-{service}-{enabled}'
            text,events=execute(args.sim,elf,key,n,delay,*options)
            trace=((int(h),int(pc,16),priv,int(ins,16),dst,int(result,16))
                   for _,h,priv,pc,ins,dst,result,_ in events)
            check(intervals(trace,elf,n)==reference,(key,'Spike mismatch'))
            summary,=[x for x in text.splitlines() if x.startswith('shared ')]
            traps='1,0' if name=='peer' else '0,0'
            check(f'traps={traps} exit=1 visible=1' in summary and
                  f'mode={service} ' in summary,summary)
            clocks=int(re.search(r'cycles=(\d+)',summary)[1])
            turns=bins(text,'predictedTaken',2,clocks)[2]
            if n==2:
                check(int(re.search(r' mixed=(\d+)',summary)[1])>0,summary)
            stats=[measure(text,h,enabled) for h in range(n)]
            if enabled==1 and name=='turns':
                check(turns and stats[0]['hits']>0,(key,stats))
            if enabled==1 and name=='switch':
                check(all(s['repaired'] and s['dropped'] and s['hits'] for s in stats),(key,stats))
            if enabled==1 and name=='pressure':
                check(stats[0]['full']>0,(key,stats))
            if enabled==2 and name=='turns':
                check(turns and stats[0]['fallback'],(key,stats))
                if service=='terrace':
                    check(stats[0]['hits'] and stats[0]['accepted'],(key,stats))
            print(key,[len(x) for x in reference],clocks,turns,
                  [(s['accepted'],s['repaired'],s['dropped'],s['fallback']) for s in stats],flush=True)


if __name__=='__main__':
    parser=ArgumentParser(description=__doc__)
    parser.add_argument('sim',type=Path)
    parser.add_argument('out',type=Path)
    args=parser.parse_args()
    args.out.mkdir(parents=True)
    for opt in ('SUMMIT_DIRECT','SUMMIT_REREAD','TERRACE_GU'):
        os.environ.pop(opt,None)
    os.environ.update(SUMMIT_FOLD='3',SUMMIT_RELAY='2',SUMMIT_GROVE='1',
                      SUMMIT_WEAVE='1',SUMMIT_TIDE='0',SUMMIT_BROOK='0',SUMMIT_LATE='1')
    for spec in [('turns',TURNS,1),('switch',SWITCH,2),('pressure',DRAIN,1),('peer',MIX,2)]:
        probe(args,*spec)
