#!/usr/bin/env python3
"""Check register copies, literal bypass and their fallback on an RV64GC hart."""
from argparse import ArgumentParser
from pathlib import Path
import os
import re
import subprocess as sp

from regression import FIX, run, compare

PROGRAMS = {
    "copies": r'''
.option norelax
.option rvc
.section .text.init,"ax"
.globl _start,tohost,fromhost
_start:
    li s0, 0x12345
    addi x0, x0, 0
    add t0, s0, x0
    or t1, s0, x0
    xor t2, s0, x0
    c.mv t3, s0
    li t4, 7
    add t4, t4, x0           # self source, then WAW replaces the value
    addi t4, s0, 0
    addi s1, x0, 1
    addi s1, s1, 2           # same-group RAW chain
    addi s0, s0, 1           # changed producer source
    add t5, s0, x0
    li t6, 0x12345
    bne t0, t6, fail
    bne t1, t6, fail
    bne t2, t6, fail
    li t6, 0x12345
    bne t3, t6, fail
    bne t4, t6, fail
    li t6, 3
    bne s1, t6, fail
    li t6, 0x12346
    bne t5, t6, fail
    j pass
fail:
    li a0, 3
    j publish
pass:
    li a0, 1
publish:
    la t0, tohost
    sd a0, 0(t0)
1:  j 1b
.section .tohost,"aw"
.balign 8
tohost: .dword 0
fromhost: .dword 0
''',
    "word_sign": r'''
.option norvc
.option norelax
.section .text.init,"ax"
.globl _start,tohost,fromhost
_start:
    lui t0, 0x80000
    li t1, -2147483648
    bne t0, t1, fail
    li t0, 0x7fffffff
    li t1, 1
    slli t1, t1, 32
    addiw s5, t1, 0         # the source has a nonzero upper half
    addw s6, zero, t1       # a word operation cannot be a 64-bit copy
    bnez s5, fail
    bnez s6, fail
    addiw t2, t0, 1
    addiw t3, t2, 1           # consumes sign-extended ADDIW result
    addw t4, t0, t0           # 0xfffffffe, sign-extended to 64 bits
    li t5, -2
    bne t4, t5, fail
    addw t6, t2, t0           # -0x80000000 + 0x7fffffff = -1
    li t5, -1
    bne t6, t5, fail
    li t5, -2147483648
    bne t2, t5, fail
    li t5, -2147483647
    bne t3, t5, fail
    xor s0, s0, s0
    sub s1, t0, t0
    bnez s0, fail
    bnez s1, fail
    j pass
fail:
    li a0, 3
    j publish
pass:
    li a0, 1
publish:
    la t0, tohost
    sd a0, 0(t0)
1:  j 1b
.section .tohost,"aw"
.balign 8
tohost: .dword 0
fromhost: .dword 0
''',
    "squash_wrap": r'''
.option norvc
.option norelax
.section .text.init,"ax"
.globl _start,tohost,fromhost
_start:
    li s0, 0
    li s1, 200
    li s3, 0
    li s4, 0
loop:
    addi s0, s0, 1
    li t0, 200
    bne s0, t0, not_last
    li s2, 0
    li s3, 0
not_last:
    beq s0, t0, branch_target
    li s2, 0x55               # squashed on the final taken branch
    addi s3, s3, 9
branch_target:
    addi s4, s4, 1
    bne s0, s1, loop
    li t0, 0
    bnez s2, fail
    bnez s3, fail
    li t1, 200
    bne s4, t1, fail
    j pass
fail:
    li a0, 3
    j publish
pass:
    li a0, 1
publish:
    la t0, tohost
    sd a0, 0(t0)
1:  j 1b
.section .tohost,"aw"
.balign 8
tohost: .dword 0
fromhost: .dword 0
''',
}

# A fresh destination does not inherit the prior occupant's ready bit.
# Later copies of the same value may skip execution once it is ready.
PROGRAMS["fresh"] = r'''
.option norelax
.option norvc
.section .text.init,"ax"
.globl _start,tohost,fromhost
_start:
    li a0, 77
    li a1, 7
    li s0, 11
    li s1, 48
1:  divu t0,a0,a1
    addi t1,t0,0
    xor t2,t0,t0
    subw t3,t0,t0
    .rept 5
    ori t4,x0,1
    .endr
    add t5,x0,t0
    bne t1,s0,fail
    bne t5,s0,fail
    bnez t2,fail
    bnez t3,fail
    addi s1,s1,-1
    bnez s1,1b
    fence.i
    .rept 32
    sub a2,s0,x0
    or a3,x0,s0
    xor a4,s0,x0
    addi a5,s0,0
    .endr
    bne a2,s0,fail
    bne a3,s0,fail
    bne a4,s0,fail
    bne a5,s0,fail
    li t0,1
    j out
fail:
    li t0,3
out:
    la t1,tohost
    sd t0,0(t1)
2:  j 2b
.section .tohost,"aw"
.balign 8
tohost: .dword 0
fromhost: .dword 0
'''


# A source first written by a real load is ready after FENCE.I. The
# long divides leave time to allocate copies below unresolved branches.
# Only the wrong path contains copies. Check the replacement writer,
# its dependent result, and the sentinel after exercising wraparound.
PROGRAMS["killed_copy"] = r'''
.option norelax
.option norvc
.section .text.init,"ax"
.globl _start,tohost,fromhost
_start:
    la s0,pair
    ld s1,0(s0)
    li s2,7
    li s3,11
    li t2,55
    fence.i
    .rept 24
    divu t0,s1,s2
    beq t0,s3,1f
    addi t2,s1,0
    addi t3,t2,0
    sd t3,8(s0)
    j fail
1:  addi t2,t0,30
    addi t3,t2,1
    li t4,42
    bne t3,t4,fail
    .endr
    fence rw,rw
    ld t5,8(s0)
    bnez t5,fail
    li a0,1
    j publish
fail:
    li a0,3
publish:
    la t0,tohost
    sd a0,0(t0)
2:  j 2b
.section .data,"aw"
.balign 16
pair: .dword 77,0
.section .tohost,"aw"
.balign 8
tohost: .dword 0
fromhost: .dword 0
'''


def exercise(sim, out, direct, name, text):
    asm, elf, ref = [out / (name + suffix) for suffix in ('.S', '.elf', '.ref')]
    asm.write_text(text)
    run('clang', '--target=riscv64-unknown-elf', '-march=rv64gc', '-mabi=lp64d',
        '-nostdlib', '-fuse-ld=lld', f'-Wl,-T,{FIX / "link.ld"}', asm, '-o', elf)
    run('spike', '--isa=rv64gc', '--priv=msu', '-m256', '--log-commits', f'--log={ref}', elf)
    for wait in (0, 5):
        for mode in range(4):
            key = f'{name}-{wait}-{mode}'
            log = out / (key + '.log')
            trace = out / (key + '.trace')
            env = dict(os.environ, SUMMIT_FOLD=str(mode), SUMMIT_RELAY='3')
            for flag in ('SUMMIT_DIRECT', 'SUMMIT_REREAD'):
                env.pop(flag, None)
            cmd = [sim, '--elf', elf, '--wait', str(wait), '--trace', trace, '--cycles', '200000']
            if direct:
                cmd.append('--direct')
            with log.open('w') as f:
                sp.run(cmd, env=env, stderr=f, stdout=f, timeout=90, check=True)
            n = compare(ref, trace)
            row, = (s for s in log.read_text().splitlines() if s.startswith('fold h=0 '))
            v = {k: int(x) for k, x in re.findall(r'(\w+)=(\d+)', row)}
            assert v['mode'] == mode and 'exit=1 visible=1' in log.read_text()
            assert v['possible'] == v['moves'] + v['unready'] + v['fresh']
            assert v['keptMoves'] <= v['moves'] and v['keptLiterals'] <= v['literals']
            assert mode & 1 or v['possible'] == 0
            assert mode & 2 or v['literals'] == 0
            if name == 'fresh' and mode & 1:
                assert v['keptMoves'] >= 128 and v['fresh'] + v['unready'] > 0, v
            if name == 'killed_copy' and mode & 1:
                assert v['moves'] > 0 and v['keptMoves'] == 0, v
            if name == 'word_sign' and mode & 2:
                assert v['keptLiterals'] > 0
            print(key, n, 'matched', row, flush=True)


if __name__ == '__main__':
    p = ArgumentParser()
    p.add_argument('sim', type=Path)
    p.add_argument('out', type=Path)
    p.add_argument('--direct', action='store_true')
    a = p.parse_args()
    a.out.mkdir(parents=True, exist_ok=True)
    for test, body in PROGRAMS.items():
        exercise(a.sim, a.out, a.direct, test, body)
