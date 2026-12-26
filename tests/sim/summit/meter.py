#!/usr/bin/env python3
"""Prove the difference between tag attempts, deliveries and rechecks."""
from argparse import ArgumentParser
from pathlib import Path
import re
from confluence import build, execute
from regression import compare, run
from revalidate import check


# Cold read, resident read, ordered write, ordered read of the same word.
# The precise dispatcher handles the final host store separately.
PROGRAM = """
.option norvc
.option norelax
.section .text.init,"ax"
.globl _start,tohost,fromhost
_start:
    la s0,shared
    ld t2,0(s0)
    fence rw,rw
    ld t3,0(s0)
    fence rw,rw
    li t4,11
    sd t4,0(s0)
    fence rw,rw
    ld t5,0(s0)
    fence rw,rw
    bne t2,t3,fail
    bne t5,t4,fail
    li t0,1
    j publish
fail:
    li t0,3
publish:
    la t1,tohost
    sd t0,0(t1)
park: j park
.section .tohost,"aw"
.balign 64
tohost: .dword 0
fromhost: .dword 0
.section .data,"aw"
.balign 64
shared: .dword 7
"""


def tables(log):
    fields = ('first','tagHit','tagMiss','attempts','accepted','service','longest')
    phases = {}
    for phase, payload in re.findall(r'^demand h=0 kind=(\w+) (.*)$', log, re.M):
        check(phase not in phases, phase)
        values = dict(re.findall(r'(\w+)=(\d+)',payload))
        phases[phase] = tuple(int(values[k]) for k in fields)
    return phases


def main():
    parser = ArgumentParser(description=__doc__)
    parser.add_argument('twin', type=Path)
    parser.add_argument('shared', type=Path)
    parser.add_argument('out', type=Path)
    args = parser.parse_args()
    args.out.mkdir(exist_ok=True, parents=True)
    elf = build(args.out, 'meter', PROGRAM)
    ref = elf.with_suffix('.spike')
    run('spike','-m256','--isa=rv64gc','--priv=msu','--log-commits',f'--log={ref}',elf)
    for key in ('twin','shared','reread'):
        twin = key=='twin'
        sim = args.twin if twin else args.shared
        opts = ['--reread'] if key=='reread' else []
        log, _ = execute(sim,elf,key,1,0,*opts)
        check(compare(ref,args.out/(key+'.trace'))==23, key)
        phases = tables(log)
        expected = {
            'early': (3,1,2,7,3,7,3) if twin else (3,2,1,94,3,94,92),
            'check': (0,)*7 if key=='shared' else (3,3,0,3,3,3,1),
            'store': (1,1,0,1,1,1,1)
        }
        check(phases==expected, f'{key}: {phases} != {expected}')
        guards = ['loads=6 stores=1 hit=6 forward=0 fills=2', 'backingWrites=1 pendingStores=0',
                  'lostL1=1 lostL2=1'] if twin else ['dAlloc=1 ', 'dDirty=0 l2Dirty=0 ramWrite=0',
                                                    'sampled=95' if key=='shared' else 'sampled=98']
        for guard in guards:
            check(guard in log, guard)
        print(key,'matched 23 retirements',phases)


if __name__=='__main__':
    main()
