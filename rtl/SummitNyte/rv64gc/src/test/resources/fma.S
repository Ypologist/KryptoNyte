    .option rvc
    .section .text.init,"ax",@progbits
    .globl _start
    .globl tohost
    .globl fromhost
_start:
    .option push
    .option norelax
    la gp, __global_pointer$
    .option pop
    la t0, tohost
    sd zero, 0(t0)
    la sp, _stack_top
    li t0, 0x6000
    csrs mstatus, t0
    la t0, fpdata
    fld f0, 0(t0)             /* 1.0 */
    fld f1, 8(t0)             /* 2.0 */
    fld f2, 16(t0)            /* 3.0 */
    fld f3, 24(t0)            /* -1.0 */
    fld f4, 32(t0)            /* 2^-53 */
    fld f5, 40(t0)            /* +infinity */
    fld f6, 48(t0)            /* +zero */
    flw f7, 56(t0)            /* 1.0f */
    flw f8, 60(t0)            /* 2.0f */
    flw f9, 64(t0)            /* 2^-24f */
    flw f10, 68(t0)           /* +infinity f */
    flw f11, 72(t0)           /* +zero f */

    /* Packet-shaped run: 6 independent FP outputs plus 2 integer ops. */
    .rept 256
    fmadd.d f16, f0, f1, f2, rne
    fmsub.d f17, f1, f2, f0, rne
    fnmsub.d f18, f1, f0, f2, rne
    fnmadd.d f19, f2, f1, f0, rne
    fmadd.s f20, f7, f8, f9, rne
    fmsub.s f21, f8, f7, f9, rne
    addi t1, t1, 1
    xori t2, t2, 0x55
    .endr

    /* True dependency chain, with each result consumed by the next FMA. */
    fld f22, 0(t0)
    fmadd.d f22, f22, f1, f2, rne
    fmadd.d f22, f22, f1, f2, rne
    fmsub.d f22, f22, f0, f3, rne
    fnmadd.d f22, f22, f0, f2, rne
    fmv.x.d t3, f22
    li t4, 0xc031000000000000
    bne t3, t4, fail

    /* f0 is writable architectural FP register zero number, not hardwired. */
    fmv.d f0, f2
    fmadd.d f0, f0, f1, f2, rne
    fmv.x.d t3, f0
    li t4, 0x4022000000000000
    bne t3, t4, fail

    /* F/D NaN boxing: valid boxed single, then malformed box reads as qNaN. */
    fmadd.s f23, f7, f8, f9, rne
    fmv.x.w t3, f23
    li t4, 0x40000000
    bne t3, t4, fail
    li t3, 0x3f800000
    fmv.d.x f24, t3
    fmadd.s f25, f24, f7, f8, rne
    fmv.x.d t3, f25
    li t4, 0xffffffff7fc00000
    bne t3, t4, fail

    /* Rounding mode and accrued flags. */
    csrw fflags, zero
    fld f27, 0(t0)
    fmadd.d f26, f27, f27, f4, rne
    fmv.x.d t3, f26
    li t4, 0x3ff0000000000000
    bne t3, t4, fail
    csrwi frm, 3
    fmadd.d f26, f27, f27, f4, dyn
    csrwi frm, 0
    fmv.x.d t3, f26
    li t4, 0x3ff0000000000001
    bne t3, t4, fail
    csrr t3, fflags
    andi t3, t3, 1             /* NX */
    beqz t3, fail
    csrw fflags, zero
    fmadd.s f26, f10, f11, f11, rne
    csrr t3, fflags
    andi t3, t3, 16            /* NV */
    beqz t3, fail

    /* Same-packet source dependency and WAW: younger writer must win. */
    fld f28, 0(t0)
    fmadd.d f29, f28, f1, f2, rne
    fmadd.d f29, f29, f1, f2, rne
    fmv.x.d t3, f29
    li t4, 0x402a000000000000
    bne t3, t4, fail

    /* Taken redirect squashes wrong-path FMA and its NV side effect. */
    csrw fflags, zero
    beq zero, zero, 1f
    fmadd.s f30, f10, f11, f11, rne
1:  csrr t3, fflags
    bnez t3, fail

    /* An illegal operation ends the packet. The handler skips the invalid FMA too. */
    la t3, trap_handler
    csrw mtvec, t3
    csrw fflags, zero
    fmadd.d f31, f1, f1, f2, rne
faulting_instruction:
    .word 0x0000000b
    fmadd.s f30, f10, f11, f11, rne /* younger invalid FMA must be killed */
after_fault:
    csrr t3, fflags
    bnez t3, fail
    fmv.x.d t3, f31
    li t4, 0x401c000000000000
    bne t3, t4, fail
    j pass
    .balign 4
trap_handler:
    csrr t3, mcause
    li t4, 2
    bne t3, t4, fail
    csrr t3, mepc
    la t4, faulting_instruction
    bne t3, t4, fail
    la t3, after_fault
    csrw mepc, t3
    mret

pass:
    li t0, 1
    la t1, tohost
    sd t0, 0(t1)
2:  j 2b
fail:
    li t0, 3
    la t1, tohost
    sd t0, 0(t1)
3:  j 3b

    .section .rodata
    .balign 8
fpdata:
    .dword 0x3ff0000000000000
    .dword 0x4000000000000000
    .dword 0x4008000000000000
    .dword 0xbff0000000000000
    .dword 0x3ca0000000000000
    .dword 0x7ff0000000000000
    .dword 0x0000000000000000
    .word 0x3f800000
    .word 0x40000000
    .word 0x33800000
    .word 0x7f800000
    .word 0x00000000
    .balign 8
    .section .tohost,"aw",@progbits
    .balign 8
tohost: .dword 0
fromhost: .dword 0
    .section .bss
    .balign 16
    .space 4096
_stack_top:
