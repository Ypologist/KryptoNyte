    .option norvc
    .section .text.init,"ax",@progbits
    .globl rvtest_entry_point
rvtest_entry_point:
    lui     t0, %hi(begin_signature)
    addi    t0, t0, %lo(begin_signature)
    lui     t1, %hi(scratch)
    addi    t1, t1, %lo(scratch)

    # Signed/unsigned high-half boundaries: 0x80000000 times 2.
    lui     s0, 0x80000
    addi    s1, x0, 2
    mul     s2, s0, s1
    mulh    s3, s0, s1
    mulhsu  s4, s0, s1
    mulhu   s5, s0, s1
    sw      s2, 0(t0)
    sw      s3, 4(t0)
    sw      s4, 8(t0)
    sw      s5, 12(t0)

    # -1 * -1 and -1 * unsigned 0xffffffff distinguish MULH/MULHSU/MULHU.
    addi    s0, x0, -1
    mul     s1, s0, s0
    mulh    s2, s0, s0
    mulhsu  s3, s0, s0
    mulhu   s4, s0, s0
    sw      s1, 16(t0)
    sw      s2, 20(t0)
    sw      s3, 24(t0)
    sw      s4, 28(t0)

    # x0 as an operand and destination; nominal write to x0 must disappear.
    mul     s5, x0, s0
    mulhu   s6, s0, x0
    mul     x0, s0, s0
    addi    s7, x0, 9
    sw      s5, 32(t0)
    sw      s6, 36(t0)
    sw      s7, 40(t0)

    # Back-to-back dependent multiply chain and repeated WAW on s8.
    addi    s8, x0, 7
    addi    s8, x0, 3
    mul     s9, s8, s8          # 9
    mul     s10, s9, s8         # 27
    mul     s11, s10, s8        # 81
    sw      s11, 44(t0)

    # Store then immediately load, followed by dependent multiply and store.
    sw      s11, 0(t1)
    lw      a0, 0(t1)
    mul     a1, a0, s8        # 243
    sw      a1, 4(t1)
    lw      a2, 4(t1)
    mul     a3, a2, s8        # 729
    sw      a3, 48(t0)

    # Ordered stores to one row, then load newest value and multiply.
    addi    s0, x0, 11
    sw      s0, 8(t1)
    addi    s0, x0, 13
    sw      s0, 8(t1)
    lw      s1, 8(t1)
    mul     s2, s1, s8          # 39
    sw      s2, 52(t0)

    # Taken branches suppress wrong-path signature and scratch writes.
    addi    s3, x0, 1
    beq     s3, s3, branch_ok
    sw      x0, 56(t0)
    sw      x0, 12(t1)
branch_ok:
    lw      s4, 12(t1)          # untouched initial scratch word is zero
    sw      s4, 56(t0)

    # Loop repeatedly reuses destinations and multiplier row/tag resources.
    addi    s5, x0, 0
    addi    s6, x0, 8
loop:
    mul     s7, s8, s8
    mul     s7, s7, s8
    add     s5, s5, s7          # 27 per iteration
    addi    s6, s6, -1
    bne     s6, x0, loop
    sw      s5, 60(t0)          # 216

    addi    s7, x0, 0x5a
    sw      s7, 64(t0)
    lui     t2, %hi(tohost)
    addi    t2, t2, %lo(tohost)
    addi    t3, x0, 1
    sw      t3, 0(t2)
1:  jal     x0, 1b

    .section .tohost,"aw",@progbits
    .align 3
    .globl tohost
    .globl fromhost
tohost:   .dword 0
fromhost: .dword 0

    .section .data,"aw",@progbits
    .align 2
scratch: .word 0, 0, 0, 0
    .globl begin_signature
    .globl end_signature
begin_signature:
    .word 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0
end_signature:

# Expected words: 0, ffffffff, ffffffff, 1, 1, 0, ffffffff, fffffffe,
# 0, 0, 9, 81, 729, 39, 0, 216, 90.
