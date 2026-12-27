#!/usr/bin/env python3
"""Count shared admission and class grants on identical RV64GC streams."""
from argparse import ArgumentParser
from pathlib import Path
import os
import re
from confluence import build, program, check, run, golden, intervals, execute, MIX

# Two independent products complement the eight basic integer paths. These
# probes demonstrate bandwidth and are never pooled with benchmark counts.
BAND = r'''
    li s0,17
    li s1,23
    .irp k,2,3,4,5,6,7,8,9
    addi s\k,zero,0
    .endr
    .rept 320
      .irp k,2,3,4,5,6,7,8,9
      addi s\k,s\k,1
      .endr
      mul t3,s0,s1
      mul t4,s1,s0
    .endr
    li t1,320
    .irp k,2,3,4,5,6,7,8,9
    bne s\k,t1,fail
    .endr
    li t1,391
    bne t3,t1,fail
    bne t4,t1,fail
'''
TURNS = r'''
    .option rvc
    li s0, 160
    li s1, 0
    li s2, 0
1:  addi s1,s1,1
    c.j 2f
    addi s1,s1,11
2:  addi s2,s2,1
    c.j 3f
    addi s2,s2,7
3:  addi s0,s0,-1
    c.bnez s0,1b
    li t0,160
    bne t0,s1,fail
    bne t0,s2,fail
    .option norvc
'''
DRAIN = r'''
    li t0,7919
    li t1,37
    li t2,0
    li t3,41
    .rept 160
      divu t0,t0,t1
      addi t2,t2,1
      mul t4,t3,t1
      addi s2,zero,3
      addi t0,t0,791
      xor t0,t0,t4
    .endr
    li t1,160
    bne t2,t1,fail
'''


def bins(log, key, size, clocks):
    values = [int(x) for x in re.search('^'+key+r' (.*)$',log,re.M)[1].split()]
    check(len(values) == size+1 and min(values) >= 0 and sum(values) == clocks,(key,values))
    return values


def gate(args, test, body, harts):
    name = test+str(harts)
    elf = build(args.out, name, program(body,harts))
    ref = elf.with_suffix('.spike')
    run('spike', f'-p{harts}', '-m256', '--isa=rv64gc','--priv=msu','--log-commits',f'--log={ref}',elf)
    reference = intervals(golden(ref),elf,harts)
    for mode,delay,opts in [('direct',0,['--direct']),('terrace',5,[])]:
        log,trace = execute(args.sim,elf,name+'-'+mode,harts,delay,*opts)
        actual = intervals(((int(h),int(pc,16),priv,int(ins,16),dst,int(value,16))
                          for _,h,priv,pc,ins,dst,value,_ in trace),elf,harts)
        check(reference==actual,(name,mode,'Spike retirement mismatch'))
        line = re.search('^shared .*$',log,re.M)[0]
        check('exit=1 visible=1' in line and 'mode='+mode in line, line)
        check(('traps=1,0 ' if test=='mixed' else 'traps=0,0 ') in line,line)
        cycles = int(re.search(r'cycles=(\d+)',line)[1])
        both,width = map(int,re.search(r'sharedDecode=(\d+) width=(\d+)',log).groups())
        check(width==args.width and (harts==2)==(both>0), (name,both,width))
        i = bins(log,'issueTotal',width,cycles)
        c = bins(log,'commitTotal',width,cycles)
        u = bins(log,'admitted',16,cycles)
        q = bins(log,'buffered',48,cycles)
        t = bins(log,'predictedTaken',2,cycles)
        a = bins(log,'allocated',width,cycles)
        d = bins(log,'decoded',width,cycles)
        if harts==2:
            check(int(re.search(r' mixed=(\d+)',line)[1])>0, line)
        if not delay and test=='band' and harts==1:
            check(min(i[width], c[width], a[width], d[width], u[16])>0, 'missing full bandwidth')
        if not delay and test=='turns' and harts==1:
            check(t[2]>40, 'two actual predicted transfers in one clock')
        print(name,mode,'matched',*[len(x) for x in actual], 'full issue/commit',i[-1],c[-1],
              'admit16',u[-1],'twoTaken',t[-1],'peak',max(k for k,n in enumerate(q) if n),flush=True)


if __name__=='__main__':
    p=ArgumentParser(description=__doc__)
    p.add_argument('sim',type=Path)
    p.add_argument('out',type=Path)
    p.add_argument('--width',required=True,type=int,choices=[8,10])
    p.add_argument('--case',choices=['all','band','turns','mixed','drain'],default='all')
    args=p.parse_args()
    args.out.mkdir(parents=True,exist_ok=True)
    for key in ('SUMMIT_DIRECT','SUMMIT_REREAD','TERRACE_GU'):
        os.environ.pop(key,None)
    os.environ.update(SUMMIT_GROVE='2',SUMMIT_FOLD='3',SUMMIT_RELAY='3')
    for name,body,harts in [('band',BAND,[1,2]),('turns',TURNS,[1,2]),
                            ('drain',DRAIN,[1]),('mixed',MIX,[2])]:
        if args.case in ('all',name):
            for n in harts:
                gate(args,name,body,n)
