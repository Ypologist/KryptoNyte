.option norvc
.option norelax
.section .text.init,"ax"
.globl _start, tohost, fromhost
_start:
    li t0, 0x6600
    csrs mstatus, t0
    la s0, scalar_in
    la s1, scalar_out
    la s2, vec_a
    la s3, vec_b
    la s4, vec_c
    la s5, vector_out
    la s6, vec_exc_num
    la s7, vec_exc_den

    # Scalar half arithmetic. Store and compare all result bits.
    flh f1, 0(s0)
    flh f2, 2(s0)
    flh f3, 4(s0)
    flh f4, 6(s0)
    fadd.h f5, f1, f2
    fsh f5, 0(s1)
    fsub.h f5, f4, f3
    fsh f5, 2(s1)
    fmul.h f5, f3, f2
    fsh f5, 4(s1)
    fdiv.h f5, f4, f2
    fsh f5, 6(s1)
    fsqrt.h f5, f4
    fsh f5, 8(s1)
    fmadd.h f5, f1, f2, f3
    fsh f5, 10(s1)
    fmsub.h f5, f1, f2, f3
    fsh f5, 12(s1)
    fnmsub.h f5, f1, f2, f3
    fsh f5, 14(s1)
    fnmadd.h f5, f1, f2, f3
    fsh f5, 16(s1)
    la t0, scalar_expect
    mv t1, s1
    li t2, 9
1:  lhu t3, 0(t0)
    lhu t4, 0(t1)
    bne t3, t4, fail
    addi t0, t0, 2
    addi t1, t1, 2
    addi t2, t2, -1
    bnez t2, 1b
    # Scalar RAW dependency chain: (1 + 2) * 3 = 9.
    fadd.h f5, f1, f2
    fmul.h f5, f5, f3
    fsh f5, 24(s1)
    lhu t0, 24(s1)
    li t1, 0x4880
    bne t0, t1, fail

    # Subnormal, infinity, and invalid NaN boxing via FLD.
    flh f1, 8(s0)
    flh f2, 8(s0)
    fadd.h f3, f1, f2
    fsh f3, 18(s1)
    flh f1, 10(s0)
    flh f2, 12(s0)
    fdiv.h f3, f1, f2
    fsh f3, 20(s1)
    fld f1, 16(s0)            # upper 48 bits zero: bad NaN box
    flh f2, 4(s0)
    fadd.h f3, f1, f2
    fsh f3, 22(s1)
    lhu t0, 18(s1)
    li t1, 2
    bne t0, t1, fail
    lhu t0, 20(s1)
    li t1, 0x7c00
    bne t0, t1, fail
    lhu t0, 22(s1)
    li t1, 0x7c00
    and t0, t0, t1
    bne t0, t1, fail

    # Scalar accrued flags: inexact 1/3, then divide-by-zero.
    csrw fflags, zero
    flh f1, 24(s0)
    flh f2, 26(s0)
    fdiv.h f3, f1, f2, rup
    fsh f3, 26(s1)
    lhu t0, 26(s1)
    li t1, 0x3556
    bne t0, t1, fail
    csrr t0, fflags
    li t1, 1
    bne t0, t1, fail
    csrw fflags, zero
    flh f1, 0(s0)
    flh f2, 12(s0)
    fdiv.h f3, f1, f2
    csrr t0, fflags
    li t1, 8
    bne t0, t1, fail

    # e16,m1 vector arithmetic with distinct source vectors.
    vsetivli t0, 4, e16, m1, tu, mu
    vle16.v v1, (s2)
    vle16.v v2, (s3)
    vle16.v v6, (s4)
    vfadd.vv v3, v1, v2
    vfsub.vv v4, v2, v1
    vfmul.vv v5, v1, v2
    vfdiv.vv v7, v2, v1
    vfsqrt.v v8, v1
    vfmacc.vv v6, v1, v2
    vse16.v v3, (s5)
    addi t0, s5, 8
    vse16.v v4, (t0)
    addi t0, s5, 16
    vse16.v v5, (t0)
    addi t0, s5, 24
    vse16.v v7, (t0)
    addi t0, s5, 32
    vse16.v v8, (t0)
    addi t0, s5, 40
    vse16.v v6, (t0)
    la t0, vector_expect
    mv t1, s5
    li t2, 24
2:  lhu t3, 0(t0)
    lhu t4, 0(t1)
    bne t3, t4, fail
    addi t0, t0, 2
    addi t1, t1, 2
    addi t2, t2, -1
    bnez t2, 2b

    # RAW dependency chain and vstart observation.
    vfadd.vv v3, v1, v2
    vfsub.vv v4, v3, v2
    vfmul.vv v5, v4, v2
    vfdiv.vv v6, v5, v2
    vfsqrt.v v7, v6
    vfmacc.vv v7, v2, v2
    csrr t0, vstart
    bnez t0, fail
    addi t0, s5, 48
    vse16.v v7, (t0)
    la t0, dep_expect
    addi t1, s5, 48
    li t2, 4
3:  lhu t3, 0(t0)
    lhu t4, 0(t1)
    bne t3, t4, fail
    addi t0, t0, 2
    addi t1, t1, 2
    addi t2, t2, -1
    bnez t2, 3b

    # Tail and zero-length accesses preserve sentinel values.
    vsetivli t0, 2, e16, m1, tu, mu
    vle16.v v9, (s2)
    addi t0, s5, 56
    vse16.v v9, (t0)
    lhu t0, 60(s5)
    li t1, 0x5555
    bne t0, t1, fail
    vsetivli t0, 0, e16, m1, tu, mu
    vle16.v v9, (s3)
    addi t0, s5, 64
    vse16.v v9, (t0)
    lhu t0, 64(s5)
    li t1, 0x6666
    bne t0, t1, fail
    lhu t0, 66(s5)
    li t1, 0x7777
    bne t0, t1, fail

    # Vector flags: 1/3 => NX, 1/0 => DZ, accrued value 9.
    csrw fflags, zero
    vsetivli t0, 2, e16, m1, tu, mu
    vle16.v v1, (s6)
    vle16.v v2, (s7)
    vfdiv.vv v3, v1, v2
    csrr t0, fflags
    li t1, 9
    bne t0, t1, fail
    csrr t0, vstart
    bnez t0, fail
    addi t0, s5, 72
    vse16.v v3, (t0)

    li t0, 1
    j publish
fail:
    li t0, 3
publish:
    la t1, tohost
    sd t0, 0(t1)
park:
    j park

.section .tohost,"aw"
.balign 8
tohost: .dword 0
fromhost: .dword 0
.section .data,"aw"
.balign 64
scalar_in:
    .half 0x3c00,0x4000,0x4200,0x4400  # 1,2,3,4
    .half 0x0001,0x7c00,0x0000
    .balign 8
    .dword 0x0000000000000000         # malformed half NaN box
    .half 0x3c00,0x4200                # 1,3
scalar_out: .space 32
scalar_expect: .half 0x4200,0x3c00,0x4600,0x4000,0x4000,0x4500,0xbc00,0x3c00,0xc500
vec_a: .half 0x3c00,0x4000,0x4200,0x4400
vec_b: .half 0x4000,0x4200,0x4400,0x4500
vec_c: .half 0x4900,0x4900,0x4900,0x4900
vector_out: .space 56
    .half 0x1111,0x2222,0x5555,0x5555,0x6666,0x7777
    .space 12
vector_expect:
    .half 0x4200,0x4500,0x4700,0x4880
    .half 0x3c00,0x3c00,0x3c00,0x3c00
    .half 0x4000,0x4600,0x4a00,0x4d00
    .half 0x4000,0x3e00,0x3d55,0x3d00
    .half 0x3c00,0x3da8,0x3eee,0x4000
    .half 0x4a00,0x4c00,0x4d80,0x4f80
dep_expect: .half 0x4500,0x4935,0x4c6f,0x4ec0
vec_exc_num: .half 0x3c00,0x3c00
vec_exc_den: .half 0x4200,0x0000
