#!/usr/bin/env python3
"""Directed RV64GC multiply/divide edge and dependency differential test.

Usage: rapids.py SIM OUT [--reference-only]
"""
from argparse import ArgumentParser
from pathlib import Path
import random
import os
import re
import subprocess as sp

from regression import FIX, compare, run

# Include signed boundaries, unsigned high-bit operands, small magnitudes,
# all-ones, zero divisors, and values whose high product halves differ.
PAIRS = [
    (0, 0), (1, 1), (-1, -1), (-(1 << 63), -1),
    (-(1 << 63), 3), ((1 << 63) - 1, -3),
    (0x7fffffff, 0x10001), (0x80000000, 0xffffffff),
    (0x123456789abcdef0, 0xfedcba9876543210),
    (0xffffffffffffffff, 0x8000000000000001),
    (0x100000001, 0x100000003), (0x7fffffff80000001, 0x80000000ffffffff),
]
# Fixed-seed operands give reproducible broad coverage without a dependency.
rng = random.Random(0x52415049)
PAIRS.extend((rng.getrandbits(64), rng.getrandbits(64)) for _ in range(4))
OPS = ('mul', 'mulh', 'mulhsu', 'mulhu', 'mulw',
       'div', 'divu', 'rem', 'remu', 'divw', 'divuw', 'remw', 'remuw')


def source():
    code = [
        '.option norvc', '.option norelax',
        '.section .text.init,"ax"', '.globl _start,tohost,fromhost',
        '_start:',
        '    li t6,0x6000', '    csrs mstatus,t6',
    ]
    # Every edge pair reaches every M operation. Rotating destination registers
    # make each result visible in the architectural retirement stream.
    rd = 5
    for op in OPS:
        for a, b in PAIRS:
            code += [f'    li t0,{a}', f'    li t1,{b}',
                     f'    {op} x{rd},t0,t1']
            rd = rd + 1 if rd < 31 else 5
        code.append('    fence.i')

    # A genuinely dependent mixed product/divide/remainder chain. Keep each
    # intermediate as an architectural destination and finish with a check.
    code += [
        '    li x18,0x7fffffffffffffed',
        '    li x19,0x100000003',
        '    mul x5,x18,x19',
        '    mulh x6,x5,x18',
        '    mulhsu x7,x6,x19',
        '    mulhu x8,x7,x5',
        '    mulw x9,x8,x18',
        '    div x10,x9,x19',
        '    rem x11,x10,x18',
        '    divu x12,x11,x19',
        '    remu x13,x12,x18',
        '    divw x14,x13,x19',
        '    remw x15,x14,x18',
        '    divuw x16,x15,x19',
        '    remuw x17,x16,x18',
        # div-by-zero and signed overflow architecturally defined results.
        '    li t0,0x8000000000000000', '    li t1,-1',
        '    div x20,t0,t1', '    rem x21,t0,t1',
        '    divw x22,t0,t1', '    remw x23,t0,t1',
        '    li t1,0', '    div x24,t0,t1', '    rem x25,t0,t1',
        '    divu x26,t0,t1', '    remu x27,t0,t1',
        '    divw x28,t0,t1', '    remw x29,t0,t1',
        '    divuw x30,t0,t1', '    remuw x31,t0,t1',
        # The branch resolves from an older divide. Its taken path kills a
        # dense mix of long-latency speculative arithmetic and a bad write.
        '    li x18,616', '    li x19,7', '    divu x20,x18,x19',
        '    li x21,0x55aa', '    bnez x20,1f',
        '    mul x21,x18,x18', '    div x21,x18,x19',
        '    remu x21,x18,x19', '    mulh x21,x18,x18',
        '1:  li t0,0x55aa', '    bne x21,t0,fail',
        '    li t0,1', '    j publish',
        'fail:', '    li t0,3',
        'publish:', '    la t1,tohost', '    sd t0,0(t1)',
        '1:  j 1b',
        '.section .tohost,"aw"', '.balign 8',
        'tohost: .dword 0', 'fromhost: .dword 0',
    ]
    return '\n'.join(code) + '\n'


def main():
    p = ArgumentParser(description=__doc__)
    p.add_argument('sim', type=Path, help='single-hart Summit simulator')
    p.add_argument('out', type=Path)
    p.add_argument('--reference-only', action='store_true')
    a = p.parse_args()
    a.out.mkdir(parents=True, exist_ok=True)
    asm, elf, ref = (a.out / f'rapids.{ext}' for ext in ('S', 'elf', 'spike'))
    asm.write_text(source())
    run('clang', '--target=riscv64-unknown-elf', '-march=rv64gc', '-mabi=lp64d',
        '-nostdlib', '-ffreestanding', '-fuse-ld=lld',
        f'-Wl,-T,{FIX / "link.ld"}', asm, '-o', elf)
    run('spike', '--isa=rv64gc', '--priv=msu', '-m256', '--log-commits',
        f'--log={ref}', elf)
    count = 0
    for line in ref.read_text().splitlines():
        if not re.match(r'core\s+0: \d 0x',line):
            continue
        count += 1
        if re.search(r'mem 0x\w+ 0x0*1$',line):
            break
    else:
        raise ValueError('no Spike completion store')
    if not 1000<count<15000:
        raise ValueError(count)
    if a.reference_only:
        print('Spike including completion store',count)
        return
    for key in ('SUMMIT_DIRECT','TERRACE_GU','SUMMIT_REREAD'):
        os.environ.pop(key,None)
    for wait in (0, 5):
        trace = a.out / f'rapids.wait{wait}.trace'
        log = a.out / f'rapids.wait{wait}.log'
        cmd = [str(a.sim), '--elf', str(elf), '--cycles', '200000',
               '--trace', str(trace), '--wait', str(wait)]
        if wait == 0:
            cmd.append('--direct')
        with log.open('w') as fd:
            sp.run(cmd, stdout=fd, stderr=fd, check=True, timeout=180)
        matched = compare(ref, trace)
        summary, = [r for r in log.read_text().splitlines() if r.startswith('shared mode=')]
        mode = 'terrace' if wait else 'direct'
        if (count!=matched or not summary.startswith(f'shared mode={mode} ') or
                'traps=0,0 exit=1 visible=1' not in summary):
            raise ValueError((count,matched,summary))
        print('rapids',mode,wait,matched,'matched Spike',summary)


if __name__ == '__main__':
    main()
