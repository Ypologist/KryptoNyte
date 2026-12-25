#!/usr/bin/env python3
"""Execute the upstream BASIC_2_THREAD bodies, check observed states against herd."""
import csv
from pathlib import Path
from argparse import ArgumentParser
import re
import subprocess as sp
from regression import FIX, run

p=ArgumentParser()
p.add_argument('suite',type=Path)
p.add_argument('out',type=Path)
p.add_argument('sim',type=Path,nargs='+')
p.add_argument('--limit',type=int)
opt=p.parse_args()
opt.out.mkdir(exist_ok=True,parents=True)
directory='tests/non-mixed-size/BASIC_2_THREAD'
rev='08728edcd99c7e1819d2d4c6789df6d5299ccb69'
if (sp.check_output(['git','rev-parse','HEAD'],cwd=opt.suite,text=True).strip()!=rev or
        sp.check_output(['git','status','--porcelain','--',directory,'model-results/herd.logs'],cwd=opt.suite)):
    raise SystemExit('Use the clean, pinned litmus suite and its herd logs')
programs=sorted((opt.suite/directory).glob('*.litmus'))
if len(programs)!=36:
    raise SystemExit('Expected the 36 basic two-thread tests')
catalog=(opt.suite/'model-results/herd.logs').read_text()


def allowed(name):
    sections=re.findall(r'^Test '+re.escape(name)+r' Allowed\nStates (\d+)\n(.*?)(?=\n(?:Ok|No|Witnesses))',catalog,re.M|re.S)
    assert len(sections)==1,name
    n,rows=sections[0]
    states=[dict(re.findall(r'([^ =;]+)=(\d+);',line)) for line in rows.splitlines()]
    assert len(states)==int(n) and all(len(row)==2 and row.keys()==states[0].keys() for row in states)
    return states


def assemble(test):
    text=test.read_text()
    assert text.splitlines()[0].split()==['RISCV',test.stem]
    pre,body=text.split('}',1)
    pairs=re.findall(r'([01]):(x[5-9])=([xy12]);',pre.split('{')[1])
    columns=body.split('exists')[0].split(';')
    assert [s.strip() for s in columns[0].split('|')]==['P0','P1']
    code=['.option norvc','.option norelax','.section .text.init,"ax"',
          '.globl _start,tohost,fromhost,begin_signature,end_signature',
          '_start:', 'bnez a0,thread1']
    for h in range(2):
        code.append(f'thread{h}:')
        for hart,reg,value in pairs:
            if int(hart)==h:
                insn='la' if value in ('x','y') else 'li'
                code.append(f'{insn} {reg},{value}')
        for pair in columns[1:]:
            if not pair.strip():
                continue
            op=pair.split('|')[h].strip()
            if not op:
                continue
            if not re.fullmatch(r'(?:lw|sw|fence|xor|add|ori|bne) [a-zA-Z0-9,()]+|LC0[01]:',op):
                raise ValueError(op)
            code.append(op)
        # No synchronization enters the source body. Use x20-x22 only
        # after it to gather the observed state and rendezvous.
        code.extend(['fence rw,rw','la x20,regout'])
        for i in range(5,11):
            code.append(f'sd x{i},{8*(6*h+i-5)}(x20)')
        if not h:
            code.append('j collect')
    code.extend(['fence rw,w','li x21,1','sd x21,96(x20)','park: j park',
                 'collect: ld x21,96(x20)','beqz x21,collect','fence rw,rw',
                 'la x22,tohost','li x21,1','sd x21,0(x22)','j park',
                 '.section .tohost,"aw"','.balign 8','tohost: .dword 0','fromhost: .dword 0',
                 '.section .data,"aw"','.balign 64','begin_signature:',
                 'x: .dword 0','y: .dword 0','regout: .zero 96','end_signature: .dword 0'])
    src=opt.out/(test.stem+'.S')
    elf=opt.out/(test.stem+'.elf')
    src.write_text('\n'.join(code)+'\n')
    run('clang','--target=riscv64-unknown-elf','-march=rv64gc','-mabi=lp64d','-nostdlib',
        '-fuse-ld=lld',f'-Wl,-T,{FIX / "link.ld"}',src,'-o',elf)
    return elf


def check(name,states,elf,runner,delay):
    stem=opt.out/f'{name}-{runner.name}-{delay}'
    sig=Path(str(stem)+'.sig')
    sig.unlink(missing_ok=True)
    if runner.name=='spike':
        cmd=['spike','-p2','--isa=rv64gc','--priv=msu','-m256',f'+signature={sig}',
             '+signature-granularity=8',elf]
    else:
        cmd=[runner,'--elf',elf,'--harts','2','--cycles','80000','--wait',str(delay),'--signature',sig]
    with Path(str(stem)+'.log').open('w') as log:
        sp.run(cmd,stdout=log,stderr=log,check=True,timeout=60)
    values=[str(int(s,16)) for s in sig.read_text().splitlines()]
    names=['x','y']+[f'{h}:x{r}' for h in (0,1) for r in range(5,11)]
    all_fields=dict(zip(names,values,strict=True))
    observed={k:all_fields[k] for k in states[0]}
    if observed not in states:
        raise ValueError((stem,observed,states))
    return [name,runner.name,delay,len(states),' '.join(f'{k}={v}' for k,v in observed.items())]


with (opt.out/'outcomes.csv').open('w',newline='') as f:
    w=csv.writer(f,lineterminator='\n')
    w.writerow(['test','implementation','wait_bound','herd_states','observed'])
    for test in programs[:opt.limit]:
        states=allowed(test.stem)
        elf=assemble(test)
        w.writerow(check(test.stem,states,elf,Path('spike'),0))
        for sim in opt.sim:
            for delay in (0,1,5,11):
                w.writerow(check(test.stem,states,elf,sim,delay))
        f.flush()
        print(test.stem,'PASS',flush=True)
