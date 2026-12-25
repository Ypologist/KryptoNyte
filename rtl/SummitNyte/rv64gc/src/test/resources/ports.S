// STRIDE=64 pairs loads in two banks. At 32, four distinct
// banks are available with eight banks but only two with four.
#ifndef STRIDE
#define STRIDE 64
#endif
.option norvc
.option norelax
.section .text.init,"ax"
.globl _start, tohost, fromhost
_start:
    la s0, arena
    li s1, 0x1122334455667788
    li s2, 0x8877665544332211
    li s3, 3
    li s4, 0
    li s5, 0
    fence.i
kernel:
    .rept 64
    ld a0, 0(s0)
    ld a1, STRIDE(s0)
    ld a2, 8(s0)
    ld a3, (STRIDE+8)(s0)
    sd s1, 16(s0)
    sd s2, 24(s0)
    addi s4, s4, 1
    addi s5, s5, 1
    .endr
    addi s3, s3, -1
    bnez s3, kernel
    ld t0, 16(s0)
    bne t0, s1, fail
    ld t0, 24(s0)
    bne t0, s2, fail
    li t0, 192
    bne s4, t0, fail
    bne s5, t0, fail
    li t0, 0x80f17e0395c27f01
    bne a0, t0, fail
    li t0, 0x0123456789abcdef
    bne a1, t0, fail
    li t0, 0xfedcba9876543210
    bne a2, t0, fail
    li t0, 0x7e03a519deedc0de
    bne a3, t0, fail
    lb t1, 3(s0)
    li t0, -107
    bne t1, t0, fail
    lbu t1, 3(s0)
    li t0, 149
    bne t1, t0, fail
    lh t1, 2(s0)
    li t0, 0xffffffffffff95c2
    bne t1, t0, fail
    lhu t1, 2(s0)
    li t0, 0x95c2
    bne t1, t0, fail
    lw t1, 4(s0)
    li t0, 0xffffffff80f17e03
    bne t1, t0, fail
    lwu t1, 4(s0)
    li t0, 0x80f17e03
    bne t1, t0, fail

    addi s5, s0, 128
    li t0, 0xaa
    sb t0, 1(s5)
    lwu t1, 0(s5)
    li t0, 0x95c2aa01
    bne t1, t0, fail
    li t0, 0x1357
    sh t0, 2(s5)
    lwu t1, 0(s5)
    li t0, 0x1357aa01
    bne t1, t0, fail
    li t0, 0x2468ace0
    sw t0, 4(s5)
    ld t1, 0(s5)
    li t0, 0x2468ace01357aa01
    bne t1, t0, fail

pass:
    li t0, 1
    j report
fail:
    li t0, 3
report:
    la t1, tohost
    sd t0, 0(t1)
1:  j 1b
.section .tohost,"aw"
.balign 8
tohost: .dword 0
fromhost: .dword 0
.section .data,"aw"
.balign 64
arena:
    .dword 0x80f17e0395c27f01
    .dword 0xfedcba9876543210
    .dword 0,0
    .dword 0x0123456789abcdef
    .dword 0x7e03a519deedc0de
    .dword 0x8877665544332211
    .dword 0x13579bdf2468ace0
    .dword 0x0123456789abcdef
    .dword 0x7e03a519deedc0de
    .zero 48
    .dword 0x80f17e0395c27f01
    .zero 4096
