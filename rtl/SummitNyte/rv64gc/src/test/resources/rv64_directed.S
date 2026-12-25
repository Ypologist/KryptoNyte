    .option rvc
    .section .text.init,"ax",@progbits
    .globl _start
    .globl tohost
    .globl fromhost
_start:
    .option push
    .option norelax
    la      gp, __global_pointer$
    .option pop
    la      t0, tohost
    sd      zero, 0(t0)
    la      sp, _stack_top

    /* Enable machine-mode floating point and double precision state. */
    li      t0, 0x6000
    csrs    mstatus, t0

    /* Basic integer dependency chain and load/use forwarding pattern. */
    li      t0, 7
    addi    t1, t0, 5
    slli    t2, t1, 2
    add     t3, t2, t0
    li      t4, 55
    bne     t3, t4, fail
    la      t5, scratch
    sd      t3, 0(t5)
    ld      t6, 0(t5)
    addi    t6, t6, -1
    li      t4, 54
    bne     t6, t4, fail

    /* Older taken redirect: younger sequential store must not commit. */
    sd      zero, 8(t5)
    li      t0, 1
    beq     t0, t0, 1f
    sd      t0, 8(t5)
    li      t1, 99
1:  ld      t2, 8(t5)
    bnez    t2, fail

    /* Younger redirect: older store commits; redirected target executes. */
    li      t0, 0x33
    sd      t0, 16(t5)
    beq     zero, zero, 2f
    sd      zero, 16(t5)
2:  ld      t1, 16(t5)
    li      t2, 0x33
    bne     t1, t2, fail

    /* MULH, MULHSU and MULHU corner patterns. */
    li      t0, -2
    li      t1, 3
    mulh    t2, t0, t1
    li      t3, -1
    bne     t2, t3, fail
    mulhsu  t2, t0, t1
    li      t3, -1
    bne     t2, t3, fail
    li      t0, -1
    li      t1, 2
    mulhu   t2, t0, t1
    li      t3, 1
    bne     t2, t3, fail
    li      t0, 0x8000000000000000
    li      t1, -1
    mulh    t2, t0, t1
    li      t3, 0
    bne     t2, t3, fail

    /* DIV/REM signed and unsigned, zero and overflow cases. */
    li      t0, -17
    li      t1, 5
    div     t2, t0, t1
    li      t3, -3
    bne     t2, t3, fail
    rem     t2, t0, t1
    li      t3, -2
    bne     t2, t3, fail
    li      t0, -1
    li      t1, 2
    divu    t2, t0, t1
    li      t3, 0x7fffffffffffffff
    bne     t2, t3, fail
    remu    t2, t0, t1
    li      t3, 1
    bne     t2, t3, fail
    div     t2, t0, zero
    li      t3, -1
    bne     t2, t3, fail
    rem     t2, t0, zero
    li      t3, -1
    bne     t2, t3, fail
    li      t0, 0x8000000000000000
    li      t1, -1
    div     t2, t0, t1
    bne     t2, t0, fail
    rem     t2, t0, t1
    bnez    t2, fail

    /* DIV[U]W/REM[U]W and sign extension of word results. */
    li      t0, -17
    li      t1, 5
    divw    t2, t0, t1
    li      t3, -3
    bne     t2, t3, fail
    remw    t2, t0, t1
    li      t3, -2
    bne     t2, t3, fail
    li      t0, 0xffffffff
    li      t1, 2
    divuw   t2, t0, t1
    li      t3, 0x7fffffff
    bne     t2, t3, fail
    remuw   t2, t0, t1
    li      t3, 1
    bne     t2, t3, fail
    li      t0, 0x80000000
    li      t1, -1
    divw    t2, t0, t1
    li      t3, -2147483648
    bne     t2, t3, fail
    remw    t2, t0, t1
    bnez    t2, fail
    addiw   t2, t1, 0
    bne     t2, t1, fail
    slliw   t2, t1, 0
    bne     t2, t1, fail
    srliw   t2, t0, 1
    li      t3, 0x40000000
    bne     t2, t3, fail
    sraiw   t2, t0, 1
    li      t3, -1073741824
    bne     t2, t3, fail

    /* Compressed instructions at distinct half-word PCs. */
    .balign 2
    c.li    s0, 9
    c.addi  s0, 1
    c.mv    s1, s0
    c.addi  s1, -2
    li      t0, 8
    bne     s1, t0, fail
    la      t0, compressed_pc_a
    la      t1, compressed_pc_b
    sub     t2, t1, t0
    li      t3, 2
    bne     t2, t3, fail
    j       compressed_pc_b
compressed_pc_a:
    c.nop
compressed_pc_b:
    c.nop

    /* LR/SC and AMOADD.D, with aq/rl ordering bits. */
    la      t0, atomic_word
    li      t1, 10
    sd      t1, 0(t0)
    lr.d.aq t2, (t0)
    addi    t2, t2, 5
    sc.d.rl t3, t2, (t0)
    bnez    t3, fail
    ld      t4, 0(t0)
    li      t5, 15
    bne     t4, t5, fail
    li      t1, 7
    amoadd.d.aqrl t2, t1, (t0)
    li      t4, 15
    bne     t2, t4, fail
    ld      t4, 0(t0)
    li      t5, 22
    bne     t4, t5, fail

    /* D FMA: tie rounds down under RNE and upward under RUP. */
    la      t0, fp_constants
    fld     f0, 0(t0)       /* 1.0 */
    fld     f1, 8(t0)       /* 2^-53 */
    fmadd.d f2, f0, f0, f1, rne
    fmv.x.d t1, f2
    li      t2, 0x3ff0000000000000
    bne     t1, t2, fail
    fmadd.d f2, f0, f0, f1, rup
    fmv.x.d t1, f2
    li      t2, 0x3ff0000000000001
    bne     t1, t2, fail

    /* F FMA plus invalid-operation flag from infinity times zero. */
    flw     f3, 16(t0)      /* 1.0f */
    flw     f4, 20(t0)      /* 2^-24 */
    fmadd.s f5, f3, f3, f4, rne
    fmv.x.w t1, f5
    li      t2, 0x3f800000
    bne     t1, t2, fail
    flw     f6, 24(t0)      /* +infinity */
    flw     f7, 28(t0)      /* +0.0f */
    fmv.w.x f8, zero
    fmv.w.x f9, zero
    fmadd.s f10, f6, f7, f8, rne
    csrr    t1, fflags
    andi    t1, t1, 16      /* NV */
    beqz    t1, fail
    fclass.s t2, f10
    andi    t2, t2, 0x300   /* quiet or signaling NaN class */
    beqz    t2, fail

    /* Clear fflags and prove a clean exact operation leaves them clear. */
    csrw    fflags, zero
    fadd.d  f2, f0, f0, rne
    csrr    t1, fflags
    bnez    t1, fail

    /* Success protocol: one 64-bit store to standard tohost symbol. */
pass:
    li      t0, 1
    la      t1, tohost
    sd      t0, 0(t1)
3:  j       3b
fail:
    li      t0, 3
    la      t1, tohost
    sd      t0, 0(t1)
4:  j       4b

    .section .rodata,"a",@progbits
    .balign 8
fp_constants:
    .dword 0x3ff0000000000000
    .dword 0x3ca0000000000000
    .word  0x3f800000
    .word  0x33800000
    .word  0x7f800000
    .word  0x00000000

    .section .bss,"aw",@nobits
    .balign 8
scratch:     .zero 24
atomic_word: .zero 8
    .balign 16
_stack:      .zero 4096
_stack_top:

    .section .tohost,"aw",@progbits
    .balign 8
tohost: .dword 0
fromhost: .dword 0
