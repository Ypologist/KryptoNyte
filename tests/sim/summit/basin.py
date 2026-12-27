#!/usr/bin/env python3
"""Sweep admission credits on one binary. Absolute counts include the harness."""
from argparse import ArgumentParser
from pathlib import Path
import os
import re

from confluence import build, program, check, run, golden, intervals, execute

# Each hart owns a different doubleword. A delayed redirect must cancel the
# next store. A long division chain holds up the head as younger operations
# fill resources. Unresolved stores can leave the address before their data.
WORK = """
    la s0,payload
    slli t0,a0,6
    add s0,s0,t0
    li s2,1
    li s3,0
    addi s4,a0,37
    sd s4,0(s0)
    .rept 5
    divu s1,s4,s2
    bnez s1,1f
    sd zero,0(s0)
    addi s10,s10,1
1:
    .rept 4
    divu s4,s4,s2
    .endr
    .rept 56
    ld t0,0(s0)
    add s3,s3,t0
    sd s4,0(s0)
    beq t0,zero,2f
2:
    .endr
    ld t1,0(s0)
    bne s4,t1,fail
    .endr
    li t0,280
    mul t0,t0,s4
    bne t0,s3,fail
"""
KEYS = ('WINDOW','RESERVE','BRANCHES','LOADS','STORES')
NAMES = ('live','unfinished','controls','loads','stores')
WIDE = (160,160,160,96,64)
BUDGETS = {
    'wide': WIDE,
    'previous': (128,128,128,64,32),
    'small': (64,64,64,32,16),
    'uneven': (73,21,5,9,7),
    **{r: WIDE[:j]+(n,)+WIDE[j+1:] for j,(r,n) in enumerate(zip(NAMES,(48,16,4,8,6)))},
}


def check_meter(text, budget, clocks, harts):
    peak = [0]*5
    for h in range(harts):
        rows = re.findall(rf'^basin h={h} resource=(\w+) cap=(\d+) clocks=(\d+) sum=(\d+) full=(\d+) peak=(\d+)$',
                          text,re.M)
        check(len(rows)==5,rows)
        for j,(key,cap,n,s,f,v) in enumerate(rows):
            cap,n,s,f,v = map(int,(cap,n,s,f,v))
            check((key,cap,n)==(NAMES[j],budget[j],clocks),rows)
            check(0<v<=cap and v<=s<=n*v and cap*f<=s and (v==cap)==(f>0),rows)
            peak[j] = max(v,peak[j])
    return peak


def trial(args, harts):
    name = 'pressure'+str(harts)
    elf = build(args.out,name,program(WORK,harts)+'.balign 64\npayload: .zero 128\n')
    ref = elf.with_suffix('.spike')
    run('spike',f'-p{harts}','-m256','--isa=rv64gc','--priv=msu','--log-commits',f'--log={ref}',elf)
    expected = intervals(golden(ref),elf,harts)
    size = [len(events) for events in expected]
    check(len(size)==harts and min(size)>1100,size)
    print('Spike',harts,'payload count',size)
    if args.reference_only:
        return
    for key,budget in BUDGETS.items():
        if harts==2 and key not in ('wide','uneven'):
            continue
        for k,n in zip(KEYS,budget):
            os.environ['SUMMIT_'+k] = str(n)
        for mode,delay,opts in [('direct',0,['--direct']),('terrace',5,[])]:
            if mode=='terrace' and key in NAMES:
                continue
            label = f'{name}-{key}-{mode}'
            log,trace = execute(args.sim,elf,label,harts,delay,*opts)
            actual = intervals(((int(h),int(pc,16),priv,int(i,16),dst,int(v,16))
                                for _,h,priv,pc,i,dst,v,_ in trace),elf,harts)
            check(actual==expected,(label,'Spike mismatch'))
            line = re.search('^shared .*$',log,re.M)[0]
            check('exit=1 visible=1' in line and 'mode='+mode in line and 'traps=0,0 ' in line,line)
            clocks = int(re.search(r'cycles=(\d+)',line)[1])
            peak = check_meter(log,budget,clocks,harts)
            if key in NAMES:
                j = NAMES.index(key)
                check(peak[j]==budget[j],(key,peak))
            if key=='wide' and harts==1 and not delay:
                check(peak[0]==160,peak)
            if harts==2:
                check(int(re.search(r' mixed=(\d+)',line)[1])>0,line)
            print(label,clocks,peak)


if __name__=='__main__':
    p = ArgumentParser()
    p.add_argument('sim',type=Path)
    p.add_argument('out',type=Path)
    p.add_argument('--reference-only',action='store_true')
    args = p.parse_args()
    args.out.mkdir(parents=True,exist_ok=True)
    os.environ.update(SUMMIT_RELAY='3',SUMMIT_FOLD='3',SUMMIT_GROVE='2',SUMMIT_WEAVE='1',
                      SUMMIT_TIDE='1',SUMMIT_LATE='1',SUMMIT_BROOK='0')
    for key in ('SUMMIT_DIRECT','TERRACE_GU','SUMMIT_REREAD'):
        os.environ.pop(key,None)
    for harts in (1,2):
        trial(args,harts)
