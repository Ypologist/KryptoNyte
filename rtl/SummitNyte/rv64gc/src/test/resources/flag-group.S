// Independent D and S groups. Check FCSR in software, and each flag
// contribution plus the retirement edge in the companion Python test.
.option norelax
.option norvc
.section .text.init,"ax"
.globl _start, tohost, fromhost, double_group, single_group
_start:
    li a0, 0x6000
    csrs mstatus, a0
    la a0, inputs
    fld f0, 0(a0)               // largest finite
    fld f1, 8(a0)               // 2
    fld f2, 16(a0)              // least positive subnormal
    fld f3, 24(a0)              // 1/2
    fld f4, 32(a0)              // zero
    fld f5, 40(a0)              // infinity
    fld f6, 48(a0)              // signaling NaN
    fld f7, 56(a0)              // one

    csrwi fflags, 8             // preserve an existing DZ
double_group:
    fmadd.d f16, f0, f1, f4, rne  // OF, NX
    fmadd.d f17, f2, f3, f4, rne  // UF, NX
    fmadd.d f18, f4, f5, f7, rne  // NV from 0 * infinity
    fmadd.d f19, f6, f7, f4, rne  // NV from sNaN
    fmadd.d f20, f3, f1, f4, rne  // exact
    fmadd.d f21, f7, f7, f2, rne  // NX
    addi t0, zero, 31
    addi a0, a0, 64
    csrr t1, fflags
    bne t0, t1, fail

    flw f0, 0(a0)
    flw f1, 4(a0)
    flw f2, 8(a0)
    flw f3, 12(a0)
    flw f4, 16(a0)
    flw f5, 20(a0)
    flw f6, 24(a0)
    flw f7, 28(a0)
    csrwi fflags, 0             // preceding DZ must disappear
single_group:
    fmadd.s f16, f3, f1, f4, rne
    fmadd.s f17, f7, f7, f2, rne
    fmadd.s f18, f6, f7, f4, rne
    fmadd.s f19, f4, f5, f7, rne
    fmadd.s f20, f2, f3, f4, rne
    fmadd.s f21, f0, f1, f4, rne
    addi t0, zero, 23
    addi t2, zero, 1
    csrr t1, fflags
    bne t0, t1, fail
    csrw fflags, zero
    csrr t1, fflags
    bnez t1, fail
    j done
fail:
    li t2, 3
done:
    la t0, tohost
    sd t2, 0(t0)
1:  j 1b

.section .rodata
.balign 8
inputs:
    .dword 0x7fefffffffffffff, 0x4000000000000000, 1, 0x3fe0000000000000
    .dword 0, 0x7ff0000000000000, 0x7ff0000000000001, 0x3ff0000000000000
    .word 0x7f7fffff, 0x40000000, 1, 0x3f000000
    .word 0, 0x7f800000, 0x7f800001, 0x3f800000
.section .tohost,"aw"
.balign 8
tohost: .dword 0
fromhost: .dword 0
