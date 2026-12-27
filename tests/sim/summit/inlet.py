#!/usr/bin/env python3
"""Cross-check scalar, FP and 128-bit vector retirement through tohost."""
from argparse import ArgumentParser
from collections import Counter
from itertools import groupby
from pathlib import Path
import os
import re
import subprocess as sp

from regression import PROJECT, compare, run

FIX = PROJECT/'src/test/resources'
CASES = {'inlet': [], 'inlet-rates': [], 'inlet-restart': [5, 7], 'inlet-disabled': [2]*4}


def check(condition, detail):
    if not condition:
        raise ValueError(detail)


def gold(root, name, traps, isa='rv64gcv'):
    obj, elf, log, ref = [root/f'{name}.{ext}' for ext in ('o','elf','spike','ref')]
    run('clang','--target=riscv64-unknown-elf',f'-march={isa}','-mabi=lp64d',
        '-c',FIX/(name+'.S'),'-o',obj)
    run('ld.lld','-m','elf64lriscv','-T',Path(__file__).resolve().parent/'workloads/link.ld',
        '--no-relax',obj,'-o',elf)
    run('spike',f'--isa={isa}','--priv=msu','-m256','--log-commits',f'--log={log}',elf)
    # Spike emits a *partial* memory event per interrupted vector operation.
    # It updates vstart and the prefix but does not retire the instruction.
    # Keep these records in .spike and require both matching subsequent PCs.
    parts, expected, regs = [], [], [0]*32
    with ref.open('w') as scalar:
        for line in log.read_text().splitlines():
            m = re.match(r'core\s+0: (\d) 0x(\w+) \(0x(\w+)\)(.*)',line)
            if not m:
                continue
            pc, word = (int(m[j],16) for j in (2,3))
            op, f, rd = word&127, word>>12&7, word>>7&31
            load, store = op==7 and f in (5,6,7), op==39 and f in (5,6,7)
            vr = re.search(r'\bv(\d+)\s+0x(\w+)',m[4])
            if vr:
                check(len(vr[2])==32 and rd==int(vr[1]),line)
                regs[rd] = int(vr[2],16)
            start = re.search(r'c8_vstart 0x(\w+)',m[4])
            if (load or store) and start and int(start[1],16):
                completed = 4 if f==5 else 2
                check(int(start[1],16)==completed and m[4].count(' mem ')==completed,line)
                parts.append((pc,5 if load else 7))
                continue
            if load or op==119 or (op==87 and f!=7):
                check(vr or ' l0 ' in m[4],line)
                expected.append((pc,word,rd,regs[rd]))
            print(line,file=scalar)
    check([k for _,k in parts]==[k for k in traps if k in (5,7)],parts)
    check(expected,name)
    return elf,ref,expected,parts


def intervals(trace):
    """Same-instruction payloads separated by the fixture's fence.i."""
    rows = [line.split() for line in trace.read_text().splitlines()]
    def supported(r):
        op = int(r[4],16)
        return op&0x707f == 0x1057
    groups = [list(g) for is_fp, g in groupby(rows, supported) if is_fp]
    bodies = [g for g in groups if len(g) in (96,32)]
    check(len(bodies)==22, list(map(len, groups)))
    layout = [('add',0), ('mul',36), ('acc',44), ('div',32), ('sqrt',19)]
    tests = layout[:2] + [('acc24',44),('acc6',44)] + layout[3:] + layout
    for idx, rows in enumerate(bodies):
        precision = ('S','D')[idx//len(tests)]
        op, f6 = tests[idx % len(tests)]
        grouped = idx % len(tests) < 6
        words = [int(r[4],16) for r in rows]
        check(len(rows)==(96 if grouped else 32) and {w>>26 for w in words}=={f6},
              (idx,op,len(rows)))
        if f6==44 and grouped:
            streams = int(op[3:])
            check([w>>7&31 for w in words]==[8+i%streams for i in range(96)],op)
        times = [int(r[0]) for r in rows]
        gaps = dict(sorted(Counter(t-s for s,t in zip(times,times[1:])).items()))
        kind = ('interleaved' if f6==44 else 'independent') if grouped else 'dependent'
        print(precision,op,kind,len(rows), 'retire span',times[-1]-times[0]+1,'gaps',gaps)


def test(args,name,traps,isa='rv64gcv'):
    elf,ref,expected,parts = gold(args.out,name,traps,isa)
    if args.reference_only:
        print(name, len(expected),'register events',len(parts),'partial memory attempts')
        return
    for delay,mode,options in [(0,'direct',['--direct']),(5,'terrace',[])]:
        base = f'{name}-{mode}'
        log, trace, vector = [args.out/(base+'.'+ext) for ext in ('log','trace','vectors')]
        env = dict(os.environ,SUMMIT_RELAY='3',SUMMIT_FOLD='3',SUMMIT_GROVE='2',
                   SUMMIT_WEAVE='1',SUMMIT_TIDE='1',SUMMIT_BROOK='0' if options else '3')
        env.pop('SUMMIT_DIRECT',None)
        with log.open('w') as f:
            sp.run([args.sim,'--elf',elf,'--wait',str(delay),'--cycles','200000',
                    '--trace',trace,'--vector-log',vector,'--traps','8',*options],
                   stdout=f,stderr=f,timeout=600,check=True,env=env)
        count = compare(ref,trace)
        text = log.read_text()
        check('exit=1 visible=1' in text and f'shared mode={mode} ' in text,base)
        seen = [(int(pc,16),int(cause,16)) for pc,cause in re.findall(
            r'^trap h0 .*? pc=(\w+) cause=(\w+)',text,re.M)]
        check([c for _,c in seen]==traps and (not parts or seen==parts),seen)
        events, grants = [], []
        for line in vector.read_text().splitlines():
            fields = line.split()
            if fields[0]=='R':
                _,cycle,hart,pc,word,dest,data = fields
                check(hart=='0',line)
                events.append((int(pc,16),int(word,16),int(dest),int(data,16)))
            else:
                check(fields[0]=='G',line)
                _,cycle,v,f = fields
                grants.append((int(v),int(f)))
                check(0 < int(v)+int(f) <= 6,line)
        check(len(events)==len(expected),(base,len(events),len(expected)))
        for j,(got,want) in enumerate(zip(events,expected)):
            check(got==want,(base,j,got,want))
        peak = max(v for v,f in grants)
        mixed = sum(v>0 and f>0 for v,f in grants)
        if name in ('inlet-rates','delta-rates') and mode=='direct':
            check(peak==6 and mixed>0,(base,peak,mixed))
            if name=='inlet-rates':
                intervals(trace)
        print(base,count,'retires',len(events),'vector results, peak',peak,'mixed',mixed)


if __name__=='__main__':
    parser = ArgumentParser()
    parser.add_argument('sim',type=Path)
    parser.add_argument('out',type=Path)
    parser.add_argument('--reference-only',action='store_true')
    args=parser.parse_args()
    args.out.mkdir(parents=True,exist_ok=True)
    for name,traps in CASES.items():
        test(args,name,traps)
