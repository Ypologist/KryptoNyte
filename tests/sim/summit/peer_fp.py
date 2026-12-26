#!/usr/bin/env python3
"""Two-hart FP isolation, mixed-latency and rename-reuse regression.

Uses the existing confluence harness and CLI contract:
    peer_fp.py SIM OUT [--wait 0|5]
Each hart up to the publication barrier is compared against separate Spike
per-hart commit streams before directed overlap and local-flag checks pass.
"""
from argparse import ArgumentParser
from pathlib import Path
import re
import subprocess as sp

from confluence import build, execute, golden, intervals, program
from revalidate import check


# Hart 0 and hart 1 use the same operation classes with independent
# architectural state. Long divides/square roots overlap the other hart's short S/D work.
# Repeated f0 destinations pressure architectural FP rename-tag recycling.
BODY = r"""
    li t0,0x6000
    csrs mstatus,t0

    # fp0 is writable/readable and is repeatedly renamed below.
    li t0,2
    fcvt.d.l f0,t0
    fcvt.l.d t1,f0
    li t2,2
    bne t1,t2,fail

    # A taken branch must discard invalid 0/0 and leave accrued flags clear.
    fmv.d.x f6,zero
    li t0,0x3ff0000000000000
    fmv.d.x f7,t0
    csrw fflags,zero
    li t0,1
    bnez t0,1f
    fdiv.d f8,f6,f6,rne
1:  csrr t1,fflags
    bnez t1,fail

    # Dynamic rounding, inexact flag, and result are both checked. 1+2^-24
    # is a halfway single-precision sum: RUP advances, RDN stays at 1.0.
    li t0,0x3f800000
    fmv.w.x f4,t0
    li t0,0x33800000
    fmv.w.x f5,t0
    li t0,3
    csrw frm,t0
    csrw fflags,zero
    fadd.s f0,f4,f5,dyn
    fmv.x.w t1,f0
    li t2,0x3f800001
    bne t1,t2,fail
    csrr t1,fflags
    li t2,1
    bne t1,t2,fail
    li t0,2
    csrw frm,t0
    csrw fflags,zero
    fadd.s f0,f4,f5,dyn
    fmv.x.w t1,f0
    li t2,0x3f800000
    bne t1,t2,fail
    csrr t1,fflags
    li t2,1
    bne t1,t2,fail

    # A deliberate hart-0-only divide-by-zero sets DZ there. Hart 1 checks
    # that the peer's exception flags never leak into its own CSR state.
    csrw fflags,zero
    bnez a0,2f
    fdiv.d f9,f7,f6,rne
    csrr t1,fflags
    li t2,8
    bne t1,t2,fail
    j 3f
2:  csrr t1,fflags
    bnez t1,fail
3:
    csrw fflags,zero

    # Setup known finite operands for all latency classes and exact checks.
    li t0,3
    fcvt.d.l f1,t0
    li t0,4
    fcvt.d.l f2,t0
    li t0,9
    fcvt.d.l f3,t0
    li t0,0x3fc00000
    fmv.w.x f4,t0                 # 1.5f
    li t0,0x40200000
    fmv.w.x f5,t0                 # 2.5f
    li t0,0x40400000
    fmv.w.x f6,t0                 # 3.0f
    li t0,0x40800000
    fmv.w.x f7,t0                 # 4.0f

    li s2,0
    li s3,96
loop:
    # S add/mul, D add/mul, FMA, divide and sqrt all execute every trip.
    fadd.s f0,f4,f5,rne
    fmul.s f0,f6,f7,rne
    fadd.d f0,f1,f2,rne
    fmul.d f0,f1,f2,rne
    fmadd.d f0,f1,f2,f2,rne
    fdiv.d f0,f3,f1,rne
    fsqrt.d f0,f3,rne
    addi s2,s2,1
    bltu s2,s3,loop

    # Check final operations and the repeated fp0 destination.
    li t0,3
    fcvt.d.l f8,t0
    feq.d t1,f0,f8
    li t2,1
    bne t1,t2,fail

    # Sustained same-destination writes exercise tag reuse independently of
    # loop retirement; check the accumulated integer result too.
    li s4,0
    li s5,1
    li s6,1
    li s7,1
    .rept 160
    add s4,s4,s5
    mul s5,s5,s6
    .endr
    li t0,160
    bne s4,t0,fail
"""


# A private sum and a common shape exercise both contexts' late addend
# reads. Their products have distinct signs/values across many tag wraps.
PAIRED = r'''
    addi s2,a0,1
    fcvt.d.l f1,s2
    fcvt.d.l f2,zero
    fcvt.d.l f3,zero
    .rept 384
    fmadd.d f2,f1,f1,f2,rne
    fnmadd.d f3,f1,f1,f3,rne
    .endr
    # A long producer ahead of the branch leaves enough time to issue
    # the wrong-path chain. Peer writes must survive this hart's repair.
    li t0,616
    li t1,7
    divu t2,t0,t1
    bnez t2,landing
    .rept 16
    fmadd.d f2,f1,f1,f2,rne
    .endr
landing:
    fcvt.l.d t0,f2
    mul t1,s2,s2
    li t2,384
    mul t1,t1,t2
    bne t0,t1,fail
    fcvt.l.d t0,f3
    bnez t0,fail
'''


def main():
    p = ArgumentParser(description=__doc__)
    p.add_argument('sim', type=Path)
    p.add_argument('out', type=Path)
    p.add_argument('--reference-only', action='store_true')
    p.add_argument('--late', action='store_true',help='also check both Estuary addend ports')
    p.add_argument('--wait', type=int, choices=(0, 5), default=5)
    args = p.parse_args()
    args.out.mkdir(parents=True, exist_ok=True)
    elf = build(args.out, 'peer-fp', program(BODY + (PAIRED if args.late else ''), 2))

    ref = elf.with_suffix('.spike')
    sp.run(['spike', '-p2', '-m256', '--isa=rv64gc', '--priv=msu',
            '--log-commits', f'--log={ref}', elf], check=True, timeout=60)
    expected = intervals(golden(ref), elf, 2)
    if args.reference_only:
        print('Spike payload lengths', *map(len,expected))
        return
    log, raw = execute(args.sim, elf, f'peer-fp-w{args.wait}', 2, args.wait, *([] if args.wait else ['--direct']))
    actual = intervals(((int(h), int(pc, 16), mode, int(insn, 16), dest, int(value, 16))
                        for _, h, mode, pc, insn, dest, value, _flags in raw), elf, 2)
    for h in range(2):
        check(expected[h] == actual[h], f'peer-fp: Spike retirement mismatch h{h}')

    shared = re.search(r'^shared .*$', log, re.M)
    check(shared is not None and 'exit=1 visible=1' in shared[0], 'HartCheck completion')
    check('traps=0,0 ' in shared[0], 'unexpected trap')
    check(int(re.search(r' mixed=(\d+)', shared[0])[1]) > 0, 'no simultaneous issue')
    check(int(re.search(r' fpMixed=(\d+)', shared[0])[1]) > 0,
          'no simultaneous floating issue')

    if args.late:
        result = re.search(r'^estuary mode=1 late=(\d+),(\d+)$',log,re.M)
        check(result and min(map(int,result.groups()))>0, 'both harts need early grants')
        print('Late grants by hart', *result.groups())
    # Count actual retired instruction classes per hart in the checked body.
    mnemonic = {h: [] for h in range(2)}
    for h, rows in enumerate(actual):
        for _pc, _mode, insn, _dest, _value in rows:
            op = insn & 0x7f
            if op in (0x43, 0x47, 0x4b, 0x4f):
                mnemonic[h].append('fma')
            elif op == 0x53:
                funct7 = insn >> 25
                if funct7 in (0x00, 0x01): mnemonic[h].append('add')
                elif funct7 in (0x08, 0x09): mnemonic[h].append('mul')
                elif funct7 in (0x0c, 0x0d): mnemonic[h].append('div')
                elif funct7 in (0x2c, 0x2d): mnemonic[h].append('sqrt')
    for h in range(2):
        for kind in ('add', 'mul', 'fma', 'div', 'sqrt'):
            check(mnemonic[h].count(kind) >= 96, f'h{h} missing retired {kind}')

    print('peer-fp PASS; Spike matched retirements', *map(len, actual),
          'mixed-hart issue', re.search(r' mixed=(\d+)', shared[0])[1],
          'simultaneous FP issue', re.search(r' fpMixed=(\d+)', shared[0])[1])


if __name__ == '__main__':
    main()
