    .option norvc
    .section .text.init,"ax",@progbits
    .globl rvtest_entry_point
rvtest_entry_point:
    li      t2, 0x6000           # enable FS in mstatus for bare-metal FP use
    csrs    mstatus, t2
    lui     t0, %hi(begin_signature)
    addi    t0, t0, %lo(begin_signature)
    lui     t1, %hi(scratch)
    addi    t1, t1, %lo(scratch)

    # Dependent single precision chain ending in a fused multiply-add:
    # (1.0 + 0.5) * 2.0 + 0.5 = 3.5.
    li      t2, 0x3f800000
    fmv.w.x f1, t2
    li      t2, 0x3f000000
    fmv.w.x f2, t2
    fadd.s  f3, f1, f2
    li      t2, 0x40000000
    fmv.w.x f4, t2
    fmadd.s f5, f3, f4, f2
    fmv.x.w t2, f5
    sw      t2, 0(t0)

    # Valid single values are NaN-boxed; malformed boxes read as canonical qNaN.
    li      t2, 0x3f800000
    fmv.w.x f6, t2
    fadd.s  f7, f6, f6
    fmv.x.w t2, f7
    sw      t2, 4(t0)
    la      t2, malformed_s
    fld     f8, 0(t2)            # upper 32 bits are zero: malformed S box
    fadd.s  f9, f8, f8
    fmv.x.w t2, f9
    sw      t2, 8(t0)

    # Binary64 load, add, and store. 1.0 + 2.0 = 3.0.
    la      t2, d_one
    fld     f10, 0(t2)
    fld     f11, 8(t2)
    fadd.d  f12, f10, f11
    fsd     f12, 8(t1)
    lw      t2, 8(t1)
    sw      t2, 12(t0)
    lw      t2, 12(t1)
    sw      t2, 16(t0)

    # Signaling NaN must set NV; then read and clear fflags.
    li      t2, 0x7f800001
    fmv.w.x f13, t2
    fsflags x0
    fadd.s  f14, f13, f6
    frflags t2
    sw      t2, 20(t0)
    fsflags x0
    frflags t2
    sw      t2, 24(t0)

    # Dynamic rounding: halfway addition is 1.0 with RNE and next float with RUP.
    li      t2, 0x3f800000
    fmv.w.x f15, t2
    li      t2, 0x33800000
    fmv.w.x f16, t2
    li      t2, 0
    fsrm    x0, t2
    fadd.s  f17, f15, f16, dyn
    fmv.x.w t2, f17
    sw      t2, 28(t0)
    li      t2, 3
    fsrm    x0, t2
    fadd.s  f18, f15, f16, dyn
    fmv.x.w t2, f18
    sw      t2, 32(t0)
    li      t2, 0
    fsrm    x0, t2

    # x0 and f0 are valid operands/destinations and have independent producers.
    fmv.s.x f0, x0
    fadd.s  f19, f0, f0
    fmv.x.w t2, f19
    sw      t2, 36(t0)
    li      t2, 0x40000000
    fmv.w.x f20, t2
    li      t2, 0x40400000
    fmv.w.x f21, t2
    fmul.s  f22, f20, f21
    fadd.s  f23, f21, f20
    fmv.x.w t2, f22
    sw      t2, 40(t0)
    fmv.x.w t2, f23
    sw      t2, 44(t0)
    fmv.w.x f0, t2
    fmv.x.w t2, f0
    sw      t2, 48(t0)
    fmv.x.w x0, f20
    fmv.x.w t2, f0
    sw      t2, 52(t0)

    # Independent memory path: store/load single, then consume it.
    li      t2, 0x40800000
    fmv.w.x f24, t2
    fsw     f24, 0(t1)
    flw     f25, 0(t1)
    fadd.s  f26, f25, f6
    fmv.x.w t2, f26
    sw      t2, 56(t0)

    # Taken branch suppresses the wrong-path sNaN operation and flag write.
    fsflags x0
    li      t2, 1
    beq     t2, t2, branch_done
    fadd.s  f27, f13, f6
    fsw     f27, 4(t1)
branch_done:
    frflags t2
    sw      t2, 60(t0)

    li      t2, 0x5a
    sw      t2, 64(t0)
    lui     t2, %hi(tohost)
    addi    t2, t2, %lo(tohost)
    li      t3, 1
    sw      t3, 0(t2)
1:  jal     x0, 1b

    .section .tohost,"aw",@progbits
    .align 3
    .globl tohost
    .globl fromhost
tohost:   .dword 0
fromhost: .dword 0

    .section .data,"aw",@progbits
    .align 3
d_one: .dword 0x3ff0000000000000, 0x4000000000000000
malformed_s: .dword 0x000000003f800000
    .align 2
scratch: .word 0, 0, 0, 0
    .globl begin_signature
    .globl end_signature
begin_signature:
    .word 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0
end_signature:
