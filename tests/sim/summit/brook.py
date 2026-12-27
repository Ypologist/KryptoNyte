#!/usr/bin/env python3
"""Directed, self-checking prefetch smoke for Brook settings 0 through 3."""
from argparse import ArgumentParser
from pathlib import Path
import os
import re
import subprocess as sp

from confluence import build
from regression import compare, run


# PC A repeatedly walks a 128-byte stride across eight 4 KiB pages.
A_COUNT = 256
A_ROUNDS = 24
A_VALUE = 0x13579BDF

# PC B reads one shuffled index and then the selected payload. The payload
# array is exactly 512 64-bit words, so it stays within one 4 KiB page.
B_COUNT = 512
B_ROUNDS = 24
B_SEED = 0x5A17


def permutation(n, seed):
    """Deterministic Fisher-Yates permutation; no runtime RNG dependency."""
    values = list(range(n))
    state = seed
    for i in range(n - 1, 0, -1):
        state = (1664525 * state + 1013904223) & 0xFFFFFFFF
        j = state % (i + 1)
        values[i], values[j] = values[j], values[i]
    return values


def checksum_a():
    return A_ROUNDS * A_COUNT * A_VALUE


def payload_value(i):
    return ((i * 0x10204081) ^ 0x2468ACE1) & 0xFFFFFFFF


def program_a():
    return f'''
.option norvc
.option norelax
.section .text.init,"ax"
.globl _start,tohost,fromhost
_start:
    la s0,a_array
    li s1,{A_ROUNDS}
    li s2,{A_COUNT}
    li s3,0
    mv s4,s0
loop_a:
    ld t0,0(s4)
    add s3,s3,t0
    addi s4,s4,128
    addi s2,s2,-1
    bnez s2,loop_a
    addi s1,s1,-1
    bnez s1,reset_a
    li t1,{checksum_a() & 0xFFFFFFFF}
    li t2,{checksum_a() >> 32}
    slli t2,t2,32
    add t1,t1,t2
    bne s3,t1,fail
    li t0,1
    j publish
reset_a:
    la s4,a_array
    li s2,{A_COUNT}
    j loop_a
fail:
    li t0,3
publish:
    la t1,tohost
    sd t0,0(t1)
1:  j 1b
.section .tohost,"aw"
.balign 8
tohost: .dword 0
fromhost: .dword 0
.section .data,"aw"
.balign 4096
a_array:
    .rept {A_COUNT}
    .dword {A_VALUE}
    .zero 120
    .endr
'''


def program_b(guard=False):
    # Some producer values would take an unchecked hint one page too far.
    # The architectural consumer masks them before address generation.
    count, rounds = (128, 4) if guard else (B_COUNT, B_ROUNDS)
    order = permutation(count, B_SEED)
    indices = [i + (512 if guard and j%16==15 else 0) for j,i in enumerate(order)]
    index_words = ','.join(map(str, indices))
    condition = 'andi t0,t0,127' if guard else ''
    payload_words = ','.join(str(payload_value(i)) for i in range(B_COUNT))
    expected = rounds * sum(payload_value(i) for i in order)
    lo, hi = expected & 0xFFFFFFFF, expected >> 32
    return f'''
.option norvc
.option norelax
.section .text.init,"ax"
.globl _start,tohost,fromhost
_start:
    la s0,b_indices
    la s1,b_payload
    li s2,{rounds}
    li s3,{count}
    li s4,0
    mv s5,s0
loop_b:
    lwu t0,0(s5)
    {condition}
    slli t0,t0,3
    add t0,t0,s1
    ld t1,0(t0)
    add s4,s4,t1
    addi s5,s5,4
    addi s3,s3,-1
    bnez s3,loop_b
    addi s2,s2,-1
    bnez s2,reset_b
    li t1,{lo}
    li t2,{hi}
    slli t2,t2,32
    add t1,t1,t2
    bne s4,t1,fail
    li t0,1
    j publish
reset_b:
    la s5,b_indices
    li s3,{count}
    j loop_b
fail:
    li t0,3
publish:
    la t1,tohost
    sd t0,0(t1)
1:  j 1b
.section .tohost,"aw"
.balign 8
tohost: .dword 0
fromhost: .dword 0
.section .data,"aw"
.balign 4096
b_payload:
    .dword {payload_words}
b_indices:
    .word {index_words}
'''


def spike_reference(out, name, source):
    elf = build(out, name, source)
    ref = elf.with_suffix('.spike')
    run('spike', '--isa=rv64gc', '--priv=msu', '-m0x80000000:0x100000',
        '--log-commits', f'--log={ref}', elf)
    return elf, ref


def verify(name, mode, text):
    if 'exit=1 visible=1' not in text or 'shared mode=terrace ' not in text:
        raise ValueError((name, mode, 'architectural pass missing'))
    guards = int(re.search(r'^brook h=0 guard=(\d+)', text, re.M).group(1))
    for bit, kind in enumerate(('stride', 'graph')):
        row = next(r for r in text.splitlines() if r.startswith(
            f'brook policy={mode} kind={kind} '))
        c = {k:int(v) for k,v in re.findall(r'(\w+)=(\d+)', row)}
        if c['offers'] != c['busy'] + c['allocated'] + c['hit']:
            raise ValueError(row)
        if c['allocated'] != sum(c[t] for t in ('useful','late','store','evicted','resident','pending')):
            raise ValueError(row)
        enabled = bool(mode & (1 << bit))
        if not enabled and c['offers']:
            raise ValueError(row)
        if enabled and bit == int(name != 'brook_stride128'):
            if not c['offers'] or (name=='brook_stride128' and not c['allocated']):
                raise ValueError((name, 'no exercised mechanism', row))
            if name in ('brook_stride128','brook_masked') and not guards:
                raise ValueError((name, 'missing page guard'))


def exercise(args, name, source):
    elf, ref = spike_reference(args.out, name, source)
    if args.spike_only:
        print(f'{name}: Spike reference generated: {ref}', flush=True)
        return
    for mode in range(4):
        trace = args.out / f'{name}-brook-{mode}.trace'
        log = args.out / f'{name}-brook-{mode}.log'
        env = dict(os.environ, SUMMIT_BROOK=str(mode), SUMMIT_GROVE='0',
                   SUMMIT_FOLD='0', SUMMIT_RELAY='0', SUMMIT_TIDE='0', SUMMIT_WEAVE='0')
        for key in ('TERRACE_PREFETCH', 'SUMMIT_DIRECT'):
            env.pop(key, None)
        with log.open('w') as fd:
            sp.run([str(args.sim), '--elf', str(elf), '--cycles', '200000',
                    '--trace', str(trace), '--wait', '5'],
                   check=True, env=env, stdout=fd, stderr=fd, timeout=900)
        matched = compare(ref, trace)
        verify(name, mode, log.read_text())
        print(f'{name} Brook={mode}: {matched} retirements matched Spike; PASS', flush=True)


def main():
    p = ArgumentParser(description=__doc__)
    p.add_argument('sim', nargs='?', type=Path, help='Summit simulator executable')
    p.add_argument('out', type=Path, help='output directory for ELF, trace, and logs')
    p.add_argument('--spike-only', action='store_true',
                   help='build the ELFs and generate only Spike reference traces')
    args = p.parse_args()
    if not args.spike_only and args.sim is None:
        p.error('sim is required unless --spike-only is set')
    args.out.mkdir(parents=True, exist_ok=True)
    exercise(args, 'brook_stride128', program_a())
    exercise(args, 'brook_gather512', program_b())
    exercise(args, 'brook_masked', program_b(True))


if __name__ == '__main__':
    main()
