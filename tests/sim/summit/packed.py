#!/usr/bin/env python3
"""Directed architectural checks for the packed SummitNyte pipeline."""
from argparse import ArgumentParser
from pathlib import Path
import re
import subprocess as sp
from regression import FIX, compare, run

PROGRAM = r'''
.option norvc
.option norelax
.section .text.init,"ax"
.globl _start,tohost,fromhost
_start:
    la t0, handler
    csrw mtvec, t0
    la sp, stack_top
    li t0, 0x6000
    csrs mstatus, t0
    la s0, scratch
    li s1, 0
    # Nested calls and returns stress redirects and return stack recovery.
    li a0, 9
    call outer
    li t0, 17
    bne a0, t0, fail
    li a0, 6
    call outer
    li t0, 14
    bne a0, t0, fail

    # Train a conditional branch toward fallthrough, then reverse its outcome.
    # On the final taken branch, its fallthrough HTIF store is speculative.
    li t0, 1
    li s6, 4
branch_train:
    beqz t0, branch_correct
    bnez s6, branch_skip_store
    li t1, 3
    la t2, tohost
    sd t1, 0(t2)
branch_skip_store:
    addi s6, s6, -1
    bnez s6, branch_train
    li t0, 0
    j branch_train
branch_correct:

    # Integer and FP divides cross a taken redirect. Wrong-path HTIF stores
    # must remain invisible even when the branch is predicted incorrectly.
    li t0, 0x7fffffff
    li t1, 37
    divu s2, t0, t1
    li t2, 0x3ff0000000000000
    fmv.d.x f0, t2
    fdiv.d f2, f0, f0
    li t3, 1
    beq t3, t3, redirect_target
    li t0, 3
    la t1, tohost
    sd t0, 0(t1)
    li t0, 0x7ff0000000000000
    fmv.d.x f4, t0
redirect_target:
    li t0, 58040098
    bne s2, t0, fail
    fmv.x.d t0, f2
    li t1, 0x3ff0000000000000
    bne t0, t1, fail

    # Dependent integer bypass after multiply, divide and remainder.
    li t0, 1234567
    li t1, 89
    mul t2, t0, t1
    divu t3, t2, t1
    remu t4, t2, t1
    bne t3, t0, fail
    bnez t4, fail

    # Several queue turnovers, with loop redirects and an accumulated result.
    li s3, 0
    li s4, 160
queue_loop:
    addi s3, s3, 1
    slli t0, s3, 3
    add t1, t0, s3
    xor t2, t1, s3
    add s1, s1, t2
    bltu s3, s4, queue_loop
    li t0, 114176
    bne s1, t0, fail

    # Partial older stores forward to aliased byte/half/dword loads.
    li t0, 0x1122334455667788
    sd t0, 0(s0)
    li t1, 0xaa
    sb t1, 1(s0)
    li t1, 0xbeef
    sh t1, 2(s0)
    li t1, 0xcafebabe
    sw t1, 4(s0)
    lbu t2, 1(s0)
    li t3, 0xaa
    bne t2, t3, fail
    lhu t2, 2(s0)
    li t3, 0xbeef
    bne t2, t3, fail
    lwu t2, 4(s0)
    li t3, 0xcafebabe
    bne t2, t3, fail
    ld t2, 0(s0)
    li t3, 0xcafebabebeefaa88
    bne t2, t3, fail

    # Precise denied store fault. Younger data and wrong-path HTIF stores
    # cannot retire; the handler validates fault PC, cause and address.
    li s5, 0
    li t0, 0x80010000
    li t1, 77
fault_store:
    sd t1, 0(t0)
    li t2, 0x80010000
    la t3, scratch
    sd t1, 8(t3)
    j fail
after_fault:
    ld t2, 8(s0)
    bnez t2, fail
    beqz s5, fail
    li t0, 1
    j stop
fail:
    li t0, 3
stop:
    la t1, tohost
    sd t0, 0(t1)
1:  j 1b

outer:
    addi sp, sp, -16
    sd ra, 8(sp)
    addi a0, a0, -1
    call inner
    addi a0, a0, 2
    ld ra, 8(sp)
    addi sp, sp, 16
    ret
inner:
    addi sp, sp, -16
    sd ra, 8(sp)
    addi a0, a0, 3
    addi a0, a0, 4
    ld ra, 8(sp)
    addi sp, sp, 16
    ret

handler:
    csrr t0, mcause
    li t1, 7
    bne t0, t1, fail
    csrr t0, mtval
    li t1, 0x80010000
    bne t0, t1, fail
    csrr t0, mepc
    la t1, fault_store
    bne t0, t1, fail
    li s5, 1
    la t0, after_fault
    csrw mepc, t0
    mret

.section .tohost,"aw"
.balign 8
tohost: .dword 0
fromhost: .dword 0
.section .data,"aw"
.balign 8
scratch: .dword 0,0
.section .bss,"aw",@nobits
.balign 16
stack_bottom: .space 4096
stack_top:
'''


def main():
    parser = ArgumentParser()
    parser.add_argument('--sim', type=Path, nargs='+', required=True)
    parser.add_argument('--out', type=Path, required=True)
    args = parser.parse_args()
    args.out.mkdir(parents=True, exist_ok=True)
    source, elf, ref = (args.out / n for n in ('packed.S', 'packed.elf', 'packed.spike'))
    source.write_text(PROGRAM)
    run('clang', '--target=riscv64-unknown-elf', '-march=rv64gc', '-mabi=lp64d',
        '-nostdlib', '-fuse-ld=lld', f'-Wl,-T,{FIX / "link.ld"}', source, '-o', elf)
    run('spike', '--isa=rv64gc', '--priv=msu', '-m0x80000000:0x10000',
        '--log-commits', f'--log={ref}', elf)
    for sim in args.sim:
        for wait in (0, 5):
            trace = args.out / f'{sim.name}-{wait}.trace'
            result = sp.run([sim, '--elf', elf, '--wait', str(wait), '--trace', trace,
                             '--cycles', '200000', '--deny-word', '0x80010000'],
                            text=True, stdout=sp.PIPE, stderr=sp.PIPE, timeout=90)
            (args.out / f'{sim.name}-{wait}.log').write_text(result.stdout + result.stderr)
            if result.returncode:
                raise RuntimeError(f'{sim} wait={wait} exited {result.returncode}: {result.stderr}')
            assert re.findall(r'cause=(\d+) tval=80010000', result.stderr) == ['7'], result.stderr
            assert re.findall(r'addr=80010000 write=(\d)', result.stderr) == ['1'], result.stderr
            count = compare(ref, trace)
            print(sim.name, wait, count, 'matched retirements', flush=True)


if __name__ == '__main__':
    main()
