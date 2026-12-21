# VectorNyte One bare-metal smoke test. No runtime, stack, syscalls or host comparison.
.option norvc
.option norelax
.section .text
.global _start
_start:
    la       a0, lhs
    la       a1, rhs
    la       a2, output
    la       a3, expected
    la       a4, signature
    li       t0, 4
    vsetvli  t1, t0, e32, m1, tu, mu
    bne      t1, t0, fail
    vle32.v  v1, (a0)
    vle32.v  v2, (a1)
    vadd.vv  v3, v1, v2
    vse32.v  v3, (a2)
check:
    lw       t2, 0(a2)
    lw       t3, 0(a3)
    bne      t2, t3, fail
    addi     a2, a2, 4
    addi     a3, a3, 4
    addi     t1, t1, -1
    bnez     t1, check
    li       a0, 1
    j        finish
fail:
    li       a0, -1
finish:
    sw       a0, 0(a4)
    ebreak

.section .data
.balign 4
lhs:       .word 0xffffffff, 0x7fffffff, 10, 0x80000000
rhs:       .word 2, 1, -17, 0x80000000
expected:  .word 1, 0x80000000, -7, 0

.section .bss
.balign 4
output:    .space 16
signature: .space 4
