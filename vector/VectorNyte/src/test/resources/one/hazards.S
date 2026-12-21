# Dependencies across both register files and two redirects over side effects.
.option norvc
.option norelax
.section .text
.global _start
_start:
    la         a0, buffer
    li         a1, 4
    li         a2, 0x89abcdef
    sw         a2, 0(a0)
    vsetvli    t0, a1, e32, m1, tu, mu
    lw         t1, 0(a0)
    vmv.v.x    v31, t1
    vmv.x.s    t2, v31
    bne        t2, a2, fail

    # The older load can still be waiting when the branch reaches X.
    lw         t3, 0(a0)
    beq        a1, t0, taken
    vse32.v    v31, (a0)
    sw         a2, 4(a0)
taken:
    j          skip
    sw         a2, 4(a0)
    .word      0
skip:
    bne        t3, t2, fail
    vsetivli   zero, 2, e32, m1, tu, mu
    addi       a3, a0, 8
    vle32.v    v31, (a3)
    vadd.vv    v31, v31, v31
    vsetvli    t0, zero, e32, m1, tu, mu
    addi       a4, a0, 16
    vse32.v    v31, (a4)

    # Inactive memory operations must ignore even a misaligned address.
    vsetivli   zero, 0, e32, m1, tu, mu
    addi       a4, a0, 1
    vle32.v    v31, (a4)
    vse32.v    v31, (a4)
    vmv.x.s    t4, v31
    addi       t4, t4, 1
    sw         t4, 32(a0)

    # Exercise little-endian byte/halfword access and integer dependencies.
    lb         t0, 3(a0)
    lbu        t1, 3(a0)
    bltu       t0, t1, fail
    bge        t0, t1, fail
    sub        t2, t1, t0
    srli       t2, t2, 8
    sb         t2, 37(a0)
    sh         t0, 38(a0)
    lh         t3, 38(a0)
    bne        t3, t0, fail
    lhu        t4, 38(a0)
    slli       t4, t4, 16
    srai       t4, t4, 16
    bne        t4, t0, fail
    jal        ra, subroutine
    sw         t5, 40(a0)
    ebreak
subroutine:
    addi       t5, zero, 7
    jalr       zero, 0(ra)
fail:
    .word      0

.section .data
.balign 4
buffer: .word 0, 0, 3, 0x80000000, 0, 0, 0, 0, 0, 0, 0
