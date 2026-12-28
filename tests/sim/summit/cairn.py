#!/usr/bin/env python3
"""Exercise a single per-hart training port when several branches retire."""
from argparse import ArgumentParser
from pathlib import Path
import os
import re

from confluence import build, program, run, golden, intervals, check, execute


# The divide holds a group of independent conditionals behind an older
# instruction. A miss by the later branch can contend with a correct one.
# Also put a store and illegal encoding in the shadow of a taken branch.
GROUP = r'''
    la s0,state
    slli t0,a0,4
    add s0,s0,t0
    li s1,0
    li s2,96
    li s3,17
    li s4,0
    li s5,0
loop:
    add t0,s1,a0
    andi t1,t0,1
    divu t2,s2,s3
    bnez zero,fail
    beqz t1,even
    addi s4,s4,1
    j joined
even:
    addi s5,s5,1
joined:
    beqz t2,fail
    bnez t2,keep
    sd s10,0(s0)
    .word 0
keep:
    addi s1,s1,1
    bne s1,s2,loop
    ld t0,0(s0)
    bnez t0,fail
    li t1,48
    bne s4,t1,fail
    bne s5,t1,fail
'''


def fields(text, name, hart):
    row, = [line for line in text.splitlines() if line.startswith(f'{name} h={hart} ')]
    return {k: int(v) for k, v in re.findall(r'(\w+)=(\d+)', row)}


def exercise(sim, out):
    elf = build(out, 'later', program(GROUP, 2))
    ref = elf.with_suffix('.spike')
    run('spike', '-p2', '-m256', '--isa=rv64gc', '--priv=msu',
        '--log-commits', f'--log={ref}', elf)
    reference = intervals(golden(ref), elf, 2)
    for service, wait, options in [('direct', 0, ['--direct']), ('terrace', 5, [])]:
        for mode in range(3):
            saved = None
            for prefer in (0, 1):
                key = f'{service}-g{mode}-p{prefer}'
                os.environ.update(SUMMIT_PREFER_ERROR=str(prefer), SUMMIT_GROVE=str(mode))
                text, events = execute(sim, elf, key, 2, wait, *options)
                rows = ((int(h), int(pc, 16), priv, int(ins, 16), dst, int(result, 16))
                        for _, h, priv, pc, ins, dst, result, _ in events)
                check(intervals(rows, elf, 2) == reference, (key, 'retirement'))
                summary, = [line for line in text.splitlines() if line.startswith('shared ')]
                check('traps=0,0 exit=1 visible=1' in summary and f'mode={service} ' in summary,
                      summary)
                if mode == 0:
                    if saved is not None:
                        check(saved == (summary, events), (key, 'local control changed'))
                    saved = summary, events
                for h in range(2):
                    t = fields(text, 'cairn', h)
                    d = fields(text, 'grove', h)
                    check(t['prefer'] == prefer and d['policy'] == mode, key)
                    check(0 < t['multi'] <= t['edges'] == d['trained'] < d['branches'], t)
                    check(0 < t['missEdges'] <= d['wrong'], t)
                    check(0 <= t['firstWrong'] <= t['missEdges'] <= t['edges'], t)
                    promote = prefer and mode
                    expected = t['missEdges'] if promote else t['firstWrong']
                    check(t['selectedWrong'] == expected == t['firstWrong'] + t['changed'], t)
                    check(t['changed'] <= t['multi'] and (not promote or t['changed'] > 0), t)
                    print(key, h, t, flush=True)


if __name__ == '__main__':
    p = ArgumentParser(description=__doc__)
    p.add_argument('sim', type=Path)
    p.add_argument('out', type=Path)
    args = p.parse_args()
    args.out.mkdir(parents=True, exist_ok=True)
    exercise(args.sim, args.out)
