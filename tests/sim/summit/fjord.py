#!/usr/bin/env python3
"""Directed scalar floating-point load/store checks for Fjord."""
from argparse import ArgumentParser
from pathlib import Path
import re
import subprocess as sp

from confluence import execute, golden
from revalidate import check
from regression import FIX, compare, run

BODY = r"""
    li t0,0x6000
    csrs mstatus,t0
    la s0,fp_data
    # Scalar transfer widths, signed zero and a preserved NaN payload.
    flh f0,0(s0)
    # Check the entire NaN box, including all 48 high bits.
    fmv.x.d t0,f0
    li t1,-32768
    bne t0,t1,fail
    flw f1,4(s0)
    fmv.x.w t0,f1
    li t1,0x7fc12345
    bne t0,t1,fail
    # FMV.X.W must sign extend a negative single-precision payload.
    li t0,0xffc12345
    fmv.w.x f21,t0
    fmv.x.w t1,f21
    li t2,0xffffffffffc12345
    bne t1,t2,fail
    fld f2,8(s0)
    fmv.x.d t0,f2
    li t1,0x7ff8123456789abc
    bne t0,t1,fail
    # A double-width store observes the half value's all-ones NaN box.
    fsd f0,112(s0)
    ld t0,112(s0)
    li t1,-32768
    bne t0,t1,fail

    # Same-number writes to separate banks and f0.
    li x5,0x12345
    flw f5,4(s0)
    lw x5,24(s0)
    li t1,0xffffffff89abcdef
    bne x5,t1,fail
    fmv.x.w t0,f5
    li t1,0x7fc12345
    bne t0,t1,fail

    # Integer base, all scalar widths, and compressed D forms.
    li t0,0x89abcdef
    sw t0,32(s0)
    flw f6,32(s0)
    fmv.x.w t0,f6
    li t1,0xffffffff89abcdef
    bne t0,t1,fail
    fsh f0,40(s0)
    flh f7,40(s0)
    fmv.x.d t0,f7
    li t1,-32768
    bne t0,t1,fail
    fsw f1,44(s0)
    flw f8,44(s0)
    fmv.x.w t0,f8
    li t1,0x7fc12345
    bne t0,t1,fail
    fsd f2,48(s0)
    fld f9,48(s0)
    fmv.x.d t0,f9
    li t1,0x7ff8123456789abc
    bne t0,t1,fail
    ld t0,8(s0)
    sd t0,56(s0)
    .option push
    .option rvc
    c.fld f10,56(s0)
    c.fsd f10,64(s0)
    .option pop
    fld f10,64(s0)
    fmv.x.d t0,f10
    li t1,0x7ff8123456789abc
    bne t0,t1,fail

    # Partially overlapping integer and FP accesses share bytes correctly.
    li t0,0xaabbccdd
    sw t0,72(s0)
    flw f11,72(s0)
    fmv.x.w t1,f11
    li t2,0xffffffffaabbccdd
    bne t1,t2,fail
    li t0,0x1122334455667788
    fmv.d.x f12,t0
    fsd f12,80(s0)
    lwu t1,84(s0)
    li t2,0x11223344
    bne t1,t2,fail
    li t0,0xaabbccdd
    sw t0,84(s0)
    fld f13,80(s0)
    fmv.x.d t1,f13
    li t2,0xaabbccdd55667788
    bne t1,t2,fail

    # Delayed arithmetic result directly feeds a store and dependent load.
    li t0,3
    fcvt.d.l f14,t0
    li t0,4
    fcvt.d.l f15,t0
    fdiv.d f16,f15,f14,rne
    fsd f16,96(s0)
    fld f17,96(s0)
    fcvt.l.d t1,f17
    li t2,1
    bne t1,t2,fail

    # Taken branch depends on DIVU; distinct wrong-path payload must vanish.
    li t0,0x7ff80000000000a5
    fmv.d.x f18,t0
    li t0,0x7ff800000000005a
    fmv.d.x f19,t0
    li t0,0x7fffffff
    li t1,3
    divu t2,t0,t1
    li t3,0x2aaaaaaa
    beq t2,t3,1f
    fsd f18,120(s0)
    j fail
1:  ld t3,120(s0)
    bnez t3,fail
    fsd f19,104(s0)
    fld f20,104(s0)
    fmv.x.d t0,f20
    li t1,0x7ff800000000005a
    bne t0,t1,fail
"""

def build(root, name):
    asm = root / (name + '.S')
    elf = asm.with_suffix('.elf')
    asm.write_text(r"""
.option norvc
.option norelax
.section .text.init,"ax"
.globl _start,tohost,fromhost
_start:
""" + BODY + r"""
finish:
    li t0,1
    la t1,tohost
finish_store:
    sd t0,0(t1)
park: j park
fail:
    li t0,3
    la t1,tohost
    sd t0,0(t1)
    j park
.section .tohost,"aw"
.balign 8
tohost: .dword 0
fromhost: .dword 0
.section .data,"aw"
.balign 64
fp_data:
    .half 0x8000
    .balign 4
    .word 0x7fc12345
    .balign 8
    .dword 0x7ff8123456789abc
    .zero 8
    .word 0x89abcdef
    .zero 100
""")
    run('clang', '--target=riscv64-unknown-elf', '-march=rv64gc_zfh', '-mabi=lp64d',
        '-nostdlib', '-fuse-ld=lld', f'-Wl,-T,{FIX/"link.ld"}', asm, '-o', elf)
    return elf

def main():
    p = ArgumentParser(description=__doc__)
    p.add_argument('sim', type=Path)
    p.add_argument('out', type=Path)
    p.add_argument('--control', action='store_true')
    p.add_argument('--reference-only', action='store_true')
    args = p.parse_args()
    args.out.mkdir(parents=True)
    elf = build(args.out, 'fjord-fp-memory')
    ref = elf.with_suffix('.spike')
    run('spike', '-m256', '--isa=rv64gc_zfh', '--priv=msu',
        '--log-commits', f'--log={ref}', elf)
    expected = list(golden(ref))
    symbols = sp.check_output(['riscv64-unknown-elf-nm', elf], text=True)
    match = re.search(r'^(\w+) [tT] finish_store$', symbols, re.M)
    check(match is not None, 'missing finish_store symbol')
    stop_pc = int(match[1], 16)
    stop = next((i for i, row in enumerate(expected) if row[1] == stop_pc), None)
    check(stop is not None, 'Spike did not retire finish_store')
    expected = expected[:stop + 1]
    fp_loads = fp_stores = 0
    for _, _, _, insn, _, _ in expected:
        if insn & 0x7f == 0x07 and (insn >> 12 & 7) in (1, 2, 3):
            fp_loads += 1
        elif insn & 0x7f == 0x27 and (insn >> 12 & 7) in (1, 2, 3):
            fp_stores += 1
        elif insn & 3 in (0,2) and (insn >> 13 & 7) == 1:
            fp_loads += 1
        elif insn & 3 in (0,2) and (insn >> 13 & 7) == 5:
            fp_stores += 1
    check((fp_loads, fp_stores) == (14, 8),
          f'Spike FP-memory operations {(fp_loads, fp_stores)} != (14, 8)')
    print('Spike reference retires', len(expected), 'instructions')
    if args.reference_only:
        return
    for label, wait, options in [('direct', 0, ['--direct']), ('terrace', 5, [])]:
        log, _ = execute(args.sim, elf, 'fjord-fp-memory-' + label, 1, wait, *options)
        trace = elf.with_name(f'fjord-fp-memory-{label}.trace')
        count = compare(ref, trace)
        check(count == len(expected), f'{label} did not reach the same publication')
        check('exit=1 visible=1' in log, f'{label}: guest did not publish success')
        counters = re.findall(r'^fjord h=0 loads=(\d+) stores=(\d+) forwarded=(\d+) replay=(\d+)$',
                              log, re.M)
        if args.control:
            check(not counters, 'unexpected wide counters on control')
            print(label, 'control matched', count, 'Spike retirements')
            continue
        check(len(counters) == 1, f'{label}: expected one Fjord FP-memory counter line')
        loads, stores, forwarded, replay = map(int, counters[0])
        check((loads, stores) == (fp_loads, fp_stores),
              f'{label} checked {(fp_loads, fp_stores)}, packed {(loads, stores)}')
        print(label, 'FP memory loads/stores/forwarded/replay', loads, stores,
              forwarded, replay)
        print(label, 'matched', count, 'Spike retirements')

if __name__ == '__main__':
    main()
