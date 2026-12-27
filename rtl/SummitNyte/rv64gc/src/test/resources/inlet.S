.option norvc
.option norelax

.section .text.init,"ax"
.globl _start, tohost, fromhost
_start:
    # Enable the scalar FP and vector state before issuing either class.
    li      t0, 0x6600
    csrs    mstatus, t0

    # Integer e32 arithmetic: add, subtract, and, or, xor.
    vsetivli t1, 4, e32, m1, tu, mu
    la      t0, i32a
    vle32.v v1, (t0)
    la      t0, i32b
    vle32.v v2, (t0)
    vadd.vv v3, v1, v2
    la      t0, out32
    vse32.v v3, (t0)
    vsub.vv v3, v1, v2
    la      t0, out32+16
    vse32.v v3, (t0)
    vand.vv v3, v1, v2
    la      t0, out32+32
    vse32.v v3, (t0)
    vor.vv  v3, v1, v2
    la      t0, out32+48
    vse32.v v3, (t0)
    vxor.vv v3, v1, v2
    la      t0, out32+64
    vse32.v v3, (t0)

    la      t0, expect_i32
    la      t1, out32
    li      t2, 20
1:  lw      t3, 0(t0)
    lw      t4, 0(t1)
    bne     t3, t4, fail
    addi    t0, t0, 4
    addi    t1, t1, 4
    addi    t2, t2, -1
    bnez    t2, 1b

    # vl=0 must leave preloaded destination words untouched.
    la      t0, zero_sentinel
    lw      t1, 0(t0)
    lw      t2, 4(t0)
    la      t3, zero_out
    lw      t4, 0(t3)
    lw      t5, 4(t3)
    vsetivli t6, 0, e32, m1, tu, mu
    vle32.v v4, (t0)
    vse32.v v4, (t3)
    lw      t6, 0(t3)
    bne     t4, t6, fail
    lw      t6, 4(t3)
    bne     t5, t6, fail

    # Tail-undisturbed e32 store with vl=2: upper words stay sentinel.
    la      t0, tail_src32
    la      t1, tail_out32
    vsetivli t2, 2, e32, m1, tu, mu
    vle32.v v5, (t0)
    vse32.v v5, (t1)
    la      t0, expect_tail32
    li      t2, 4
2:  lw      t3, 0(t0)
    lw      t4, 0(t1)
    bne     t3, t4, fail
    addi    t0, t0, 4
    addi    t1, t1, 4
    addi    t2, t2, -1
    bnez    t2, 2b

    # e64 integer operations and memory path, VLMAX=2.
    la      t0, i64a
    la      t1, i64b
    vsetivli t2, 2, e64, m1, tu, mu
    vle64.v v1, (t0)
    vle64.v v2, (t1)
    vadd.vv v3, v1, v2
    la      t0, out64
    vse64.v v3, (t0)
    vsub.vv v3, v1, v2
    la      t0, out64+16
    vse64.v v3, (t0)
    vand.vv v3, v1, v2
    la      t0, out64+32
    vse64.v v3, (t0)
    vor.vv  v3, v1, v2
    la      t0, out64+48
    vse64.v v3, (t0)
    vxor.vv v3, v1, v2
    la      t0, out64+64
    vse64.v v3, (t0)
    la      t0, expect_i64
    la      t1, out64
    li      t2, 10
3:  ld      t3, 0(t0)
    ld      t4, 0(t1)
    bne     t3, t4, fail
    addi    t0, t0, 8
    addi    t1, t1, 8
    addi    t2, t2, -1
    bnez    t2, 3b

    # e64 tail-undisturbed check (vl=1, second lane remains sentinel).
    la      t0, tail_src64
    la      t1, tail_out64
    vsetivli t2, 1, e64, m1, tu, mu
    vle64.v v5, (t0)
    vse64.v v5, (t1)
    ld      t3, 0(t1)
    li      t4, 0x0123456789abcdef
    bne     t3, t4, fail
    ld      t3, 8(t1)
    li      t4, 0x76543210fedcba98
    bne     t3, t4, fail

    # e32 vector floating point. The six independent operations below
    # form a burst; the later sequence checks dependency forwarding.
    vsetivli t0, 4, e32, m1, tu, mu
    la      t1, fa32
    vle32.v v1, (t1)       # 1, 4, 9, 16
    la      t1, fb32
    vle32.v v2, (t1)       # 2, 3, 4, 5
    la      t1, fc32
    vle32.v v6, (t1)       # 10, 10, 10, 10
    vfadd.vv v3, v1, v2
    vfsub.vv v4, v1, v2
    vfmul.vv v5, v1, v2
    vfmacc.vv v6, v1, v2
    vfdiv.vv v7, v1, v2
    vfsqrt.v v8, v1
    la      t1, out_f32
    vse32.v v3, (t1)
    la      t1, out_f32+16
    vse32.v v4, (t1)
    la      t1, out_f32+32
    vse32.v v5, (t1)
    la      t1, out_f32+48
    vse32.v v6, (t1)
    la      t1, out_f32+64
    vse32.v v7, (t1)
    la      t1, out_f32+80
    vse32.v v8, (t1)
    la      t0, expect_f32
    la      t1, out_f32
    li      t2, 24
4:  lw      t3, 0(t0)
    lw      t4, 0(t1)
    bne     t3, t4, fail
    addi    t0, t0, 4
    addi    t1, t1, 4
    addi    t2, t2, -1
    bnez    t2, 4b

    # RAW chains across vector operations, then six independent scalar
    # FP operations in the same instruction stream.
    vfadd.vv v3, v1, v2
    vfsub.vv v4, v3, v2
    vfmul.vv v5, v4, v2
    vfdiv.vv v6, v5, v2
    vfsqrt.v v7, v6
    vfmacc.vv v7, v2, v2
    fmv.w.x f0, zero
    li      t0, 0x3f800000
    fmv.w.x f1, t0
    li      t0, 0x40000000
    fmv.w.x f2, t0
    li      t0, 0x40400000
    fmv.w.x f3, t0
    li      t0, 0x40800000
    fmv.w.x f4, t0
    li      t0, 0x40a00000
    fmv.w.x f5, t0
    li      t0, 0x41100000
    fmv.w.x f6, t0
    # Six independent scalar FP operations follow the vector burst above.
    fadd.s  f7, f1, f2
    fsub.s  f8, f4, f3
    fmul.s  f9, f3, f2
    fdiv.s  f10, f6, f4
    fsqrt.s f11, f4
    fmadd.s f12, f1, f2, f3
    fmv.x.w t0, f7
    li      t1, 0x40400000
    bne     t0, t1, fail
    # Scalar RAW chain, independent of the vector RAW chain above.
    fadd.s  f13, f1, f2
    fmul.s  f13, f13, f3
    fmv.x.w t0, f13
    li      t1, 0x41100000
    bne     t0, t1, fail

    # e64 FP datapath checks for the same required operation family.
    vsetivli t0, 2, e64, m1, tu, mu
    la      t1, fa64
    vle64.v v1, (t1)       # 1, 4
    la      t1, fb64
    vle64.v v2, (t1)       # 2, 3
    la      t1, fc64
    vle64.v v6, (t1)       # 10, 10
    vfadd.vv v3, v1, v2
    vfsub.vv v4, v1, v2
    vfmul.vv v5, v1, v2
    vfmacc.vv v6, v1, v2
    vfdiv.vv v7, v1, v2
    vfsqrt.v v8, v1
    la      t1, out_f64
    vse64.v v3, (t1)
    la      t1, out_f64+16
    vse64.v v4, (t1)
    la      t1, out_f64+32
    vse64.v v5, (t1)
    la      t1, out_f64+48
    vse64.v v6, (t1)
    la      t1, out_f64+64
    vse64.v v7, (t1)
    la      t1, out_f64+80
    vse64.v v8, (t1)
    la      t0, expect_f64
    la      t1, out_f64
    li      t2, 12
5:  ld      t3, 0(t0)
    ld      t4, 0(t1)
    bne     t3, t4, fail
    addi    t0, t0, 8
    addi    t1, t1, 8
    addi    t2, t2, -1
    bnez    t2, 5b

    # Vector 0/0 and 1/0 must accrue NV and DZ respectively.
    csrw    fflags, zero
    la      t0, fexc_num
    la      t1, fexc_den
    vsetivli t2, 4, e32, m1, tu, mu
    vle32.v v1, (t0)
    vle32.v v2, (t1)
    vfdiv.vv v3, v1, v2
    csrr    t0, fflags
    li      t1, 0x18
    bne     t0, t1, fail
    la      t0, out_exc
    vse32.v v3, (t0)
    la      t0, expect_exc
    la      t1, out_exc
    li      t2, 4
6:  lw      t3, 0(t0)
    lw      t4, 0(t1)
    bne     t3, t4, fail
    addi    t0, t0, 4
    addi    t1, t1, 4
    addi    t2, t2, -1
    bnez    t2, 6b
    li      t0, 1
    j       publish

fail:
    li      t0, 3
publish:
    la      t1, tohost
    sd      t0, 0(t1)
park:
    j       park

.section .tohost,"aw"
.balign 8
tohost:   .dword 0
fromhost: .dword 0

.section .data,"aw"
.balign 64
i32a: .word 0x0f0f0f0f, 0xaaaaaaaa, 0x12345678, 0xffffffff
i32b: .word 0x00ff00ff, 0x55555555, 0x87654321, 0x00000000
expect_i32:
    .word 0x100e100e, 0xffffffff, 0x99999999, 0xffffffff
    .word 0x0e100e10, 0x55555555, 0x8acf1357, 0xffffffff
    .word 0x000f000f, 0x00000000, 0x02244220, 0x00000000
    .word 0x0fff0fff, 0xffffffff, 0x97755779, 0xffffffff
    .word 0x0ff00ff0, 0xffffffff, 0x95511559, 0xffffffff
out32: .space 80
zero_sentinel: .word 0x1234abcd, 0x9876fedc
zero_out: .word 0xcafebabe, 0xdeadbeef
tail_src32: .word 0x11223344, 0x55667788, 0x99aabbcc, 0xddeeff00
tail_out32: .word 0x01020304, 0x05060708, 0xa1a2a3a4, 0xb1b2b3b4
expect_tail32: .word 0x11223344, 0x55667788, 0xa1a2a3a4, 0xb1b2b3b4

i64a: .dword 0x0f0f0f0f0f0f0f0f, 0xaaaaaaaaaaaaaaaa
i64b: .dword 0x00ff00ff00ff00ff, 0x5555555555555555
expect_i64:
    .dword 0x100e100e100e100e, 0xffffffffffffffff
    .dword 0x0e100e100e100e10, 0x5555555555555555
    .dword 0x000f000f000f000f, 0x0000000000000000
    .dword 0x0fff0fff0fff0fff, 0xffffffffffffffff
    .dword 0x0ff00ff00ff00ff0, 0xffffffffffffffff
out64: .space 80
tail_src64: .dword 0x0123456789abcdef, 0x1111222233334444
tail_out64: .dword 0xfeedfacecafebeef, 0x76543210fedcba98

fa32: .word 0x3f800000, 0x40800000, 0x41100000, 0x41800000
fb32: .word 0x40000000, 0x40400000, 0x40800000, 0x40a00000
fc32: .word 0x41200000, 0x41200000, 0x41200000, 0x41200000
expect_f32:
    .word 0x40400000, 0x40e00000, 0x41500000, 0x41a80000
    .word 0xbf800000, 0x3f800000, 0x40a00000, 0x41300000
    .word 0x40000000, 0x41400000, 0x42100000, 0x42a00000
    .word 0x41400000, 0x41b00000, 0x42380000, 0x42b40000
    .word 0x3f000000, 0x3faaaaab, 0x40100000, 0x404ccccd
    .word 0x3f800000, 0x40000000, 0x40400000, 0x40800000
out_f32: .space 96

fa64: .dword 0x3ff0000000000000, 0x4010000000000000
fb64: .dword 0x4000000000000000, 0x4008000000000000
fc64: .dword 0x4024000000000000, 0x4024000000000000
expect_f64:
    .dword 0x4008000000000000, 0x401c000000000000
    .dword 0xbff0000000000000, 0x3ff0000000000000
    .dword 0x4000000000000000, 0x4028000000000000
    .dword 0x4028000000000000, 0x4036000000000000
    .dword 0x3fe0000000000000, 0x3ff5555555555555
    .dword 0x3ff0000000000000, 0x4000000000000000
out_f64: .space 96

fexc_num: .word 0x00000000, 0x3f800000, 0x40000000, 0x40400000
fexc_den: .word 0x00000000, 0x00000000, 0x40000000, 0x40400000
expect_exc: .word 0x7fc00000, 0x7f800000, 0x3f800000, 0x3f800000
out_exc: .space 16
