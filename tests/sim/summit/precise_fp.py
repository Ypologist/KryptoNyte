#!/usr/bin/env python3
"""Precise FP redirect regression for two active harts on Shoal.

The older inexact add must preserve NX. Each hart then waits on a long integer
quotient before a branch resolves. Compare a speculative FP burst
with a control that changes only the unretired bytes. Check surviving
destinations, CSR flags and both architectural streams. A six-wide
grant does not identify which individual divides entered the pipes.
"""
from argparse import ArgumentParser
from pathlib import Path
import re
import subprocess as sp

from confluence import build, execute, golden, intervals, program
from revalidate import check


BODY = r"""
    li t0,0x6000
    csrs mstatus,t0

    # Establish a known architectural value, then accrue only NX in an older
    # FP operation. The branch below cannot resolve until its DIVU completes.
    li t0,5
    fcvt.d.l f8,t0
    fcvt.d.l f12,t0
    fmv.d.x f6,zero
    li t0,0x3f800000
    fmv.w.x f1,t0
    li t0,0x33800000
    fmv.w.x f2,t0
    csrw fflags,zero
    fadd.s f9,f1,f2,rne

    .balign 64
    li t1,0x7fffffff
    li t2,3
    li t3,0x2aaaaaaa
    divu t0,t1,t2
    beq t0,t3,target
wrongpath:
    # Both operations are younger than the unresolved branch. NV also writes
    # the previously committed f8, so a delayed stale return is observable.
    fdiv.d f8,f6,f6,rne
    fdiv.d f10,f12,f6,rne
    .rept 16
    fmadd.d f9,f12,f12,f12,rne
    .endr
    li s2,0x111
    j fail

target:
    # Keep checking late enough for every Shoal FP latency to have returned.
    .rept 32
    addi s3,s3,1
    .endr
    li t0,5
    fcvt.d.l f11,t0
    feq.d t1,f8,f11
    li t2,1
    bne t1,t2,fail
    fmv.x.w t1,f9
    li t2,0x3f800000
    bne t1,t2,fail
    csrr t1,fflags
    li t2,1
    bne t1,t2,fail
"""


def main():
    p = ArgumentParser(description=__doc__)
    p.add_argument('sim', type=Path)
    p.add_argument('out', type=Path)
    p.add_argument('--wait', type=int, choices=(0, 5), required=True)
    args = p.parse_args()
    args.out.mkdir(parents=True, exist_ok=True)
    burst = exercise(args, True)
    control = exercise(args, False)
    check(burst == control, 'changing unretired bytes changed retirement')


def exercise(args, enabled):
    name = f'precise-fp-{int(enabled)}-w{args.wait}'
    body = BODY
    if not enabled:
        # Explicit 32-bit NOPs. Assembly relaxation must not move the target.
        body = re.sub(r'^    (?:fdiv|fmadd)\.d .*$', '    .4byte 0x00000013',
                      body, flags=re.M)
    elf = build(args.out, name, program(body, 2))

    ref = elf.with_suffix('.spike')
    sp.run(['spike', '-p2', '-m256', '--isa=rv64gc', '--priv=msu',
            '--log-commits', f'--log={ref}', elf], check=True, timeout=60)
    expected = intervals(golden(ref), elf, 2)

    log, raw = execute(args.sim, elf, name, 2,
                       args.wait, *([] if args.wait else ['--direct']))
    actual = intervals(((int(h), int(pc, 16), mode, int(insn, 16), dest,
                         int(value, 16))
                        for _, h, mode, pc, insn, dest, value, _flags in raw),
                       elf, 2)
    for h in range(2):
        check(expected[h] == actual[h], f'precise FP: Spike retirement mismatch h{h}')

    shared = re.search(r'^shared .*$', log, re.M)
    check(shared is not None and 'exit=1 visible=1' in shared[0],
          'HartCheck completion')
    check('traps=0,0 ' in shared[0], 'unexpected trap')
    full = int(re.search(r' fpFull=(\d+)', shared[0])[1])
    check((full > 0) == enabled, 'six-wide grant witness')
    for h in range(2):
        hart = re.search(rf'^hart={h} .*$', log, re.M)
        check(hart is not None, f'missing hart {h} counters')
        redirects = re.search(r' redirects=(\d+)', hart[0])
        check(redirects is not None and int(redirects[1]) >= 1,
              f'h{h} branch did not redirect')

    # Explicitly ensure no younger wrong-path instruction retired in either
    # architectural stream. The full stream comparison above checks values.
    symbols = sp.check_output(['riscv64-unknown-elf-nm', elf], text=True)
    def address(name):
        m = re.search(rf'^(\w+) \w {name}$', symbols, re.M)
        check(m is not None, f'missing symbol {name}')
        return int(m[1], 16)
    lo, hi = address('wrongpath'), address('target')
    for h, rows in enumerate(actual):
        check(not any(lo <= row[0] < hi for row in rows),
              f'h{h} retired a wrong-path FP candidate')

    print(f'precise-fp PASS wait={args.wait} fpFull={full} Spike matched retirements',
          *map(len, actual), 'redirects',
          *(re.search(rf'^hart={h} .* redirects=(\d+)', log, re.M)[1]
            for h in range(2)))
    return actual


if __name__ == '__main__':
    main()
