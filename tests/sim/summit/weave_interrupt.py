#!/usr/bin/env python3
"""Prove a precise timer prefix across repeated overwrites of one destination."""
from argparse import ArgumentParser
from pathlib import Path
import os
import re
import subprocess as sp

from confluence import build
from interrupt import check

# The value in s1 before each store is the low byte of the iteration number.
# The handler copies the interrupted value and the last *visible* store before
# returning. Neither a pending store nor the eventual second shift may leak.
SOURCE = """
.option norvc
.option norelax
.section .text.init,"ax"
.globl _start, tohost, fromhost, pairs, finish
_start:
    la s0, shared
    li s1, 0
    li s2, 0
    la t1, handler
    csrw mtvec, t1
    li t0, 0x2004000
    li t1, 0x200bff8
    ld t2, 0(t1)
    addi t2,t2,DELAY
    sd t2,0(t0)
    li t1,128
    csrw mie,t1
    csrsi mstatus,8
pairs:
    .rept 321
    addi s1,s1,1
    slli s1,s1,56
    srli s1,s1,56
    sd s1,0(s0)
    .endr
finish:
    csrci mstatus,8
    li t1,1
    bne s2,t1,error
    li t1,65
    bne s1,t1,error
    ld t2,0(s0)
    bne t1,t2,error
    li a0,1
    j publish
handler:
    mv t4,s1
    ld t5,0(s0)
    li t1,-1
    sd t1,0(t0)
    addi s2,s2,1
    mret
error:
    li a0,3
publish:
    la t1,tohost
    sd a0,0(t1)
park: j park
.section .tohost,"aw"
.balign 8
tohost: .dword 0
fromhost: .dword 0
.section .data,"aw"
.balign 64
shared: .dword 0
"""


def probe(sim, out, ticks, wait, direct):
    name = f'prefix-{ticks}-{wait}-{"ram" if direct else "cache"}'
    elf = build(out, name, SOURCE.replace("DELAY", str(ticks)))
    text = sp.check_output(['riscv64-unknown-elf-nm', elf], text=True)
    start = int(re.search(r'^(\w+) \w pairs$', text, re.M)[1], 16)
    log, trace = elf.with_suffix('.log'), elf.with_suffix('.trace')
    env = dict(os.environ, SUMMIT_WEAVE='1', SUMMIT_FOLD='3', SUMMIT_GROVE='1',
               SUMMIT_RELAY='2')
    for option in ('SUMMIT_DIRECT', 'TERRACE_GU', 'SUMMIT_REREAD'):
        env.pop(option, None)
    with log.open('w') as fd:
        sp.run([sim, '--harts', '1', '--elf', elf, '--wait', str(wait),
                '--cycles', '200000', '--trace', trace] + (['--direct'] if direct else []),
               stdout=fd, stderr=fd, timeout=300, env=env, check=True)
    result = log.read_text()
    traps = re.findall(r'^trap .*pc=(\w+) cause=(\w+) tval=(\w+)', result, re.M)
    check(len(traps) == 1 and traps[0][1:] == ('8000000000000007', '0'), name)
    pc = int(traps[0][0], 16)
    check(start < pc < start + 321*16 and (pc-start) % 4 == 0, 'timer outside body')
    prior, pos = divmod((pc-start)//4, 4)
    value = [prior % 256, prior % 256 + 1, ((prior+1) % 256) << 56, (prior+1) % 256][pos]
    rows = [r.split() for r in trace.read_text().splitlines()]
    pcs = [int(r[3], 16) for r in rows]
    check([a for a in pcs if start <= a < start+321*16] == list(range(start,start+321*16,4)),
          'missing or repeated instruction')
    check(int(rows[pcs.index(pc)-1][4], 16) == 0x30200073, 'wrong resume PC')
    for dest, want in [('x29', value), ('x30', prior % 256)]:
        check([int(r[6], 16) for r in rows if r[5] == dest] == [want],
              f'{name} interrupted register or memory mismatch {dest} at {prior}/{pos}')
    n = int(re.search(r'^weave h=0 .*? retired=(\d+)', result, re.M)[1])
    check(n >= 200 and 'exit=1 visible=1' in result, 'pair coverage or failed exit')
    print(name, 'mepc', hex(pc), 'iterations', prior, 'position', pos,
          'register', hex(value), 'stored', prior % 256, 'combined', n, flush=True)
    return pos


if __name__ == '__main__':
    p = ArgumentParser(description=__doc__)
    p.add_argument('sim', type=Path)
    p.add_argument('out', type=Path)
    args = p.parse_args()
    args.out.mkdir(parents=True, exist_ok=True)
    positions = {probe(args.sim, args.out, 256, w, direct)
                 for w, direct in [(0, True), (5, False)]}
    check(2 in positions, 'no interrupt before the second shift')
    check(3 in positions, 'no interrupt before the store')
