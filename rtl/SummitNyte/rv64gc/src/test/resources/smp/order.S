/* Two-hart outcome checks. The linker zeroes DRAM before either hart starts.
   MP and SB use the usual litmus-tests-riscv idioms. TEST=3 checks .rl/.aq
   and TEST=4 checks a reservation invalidated by a conflicting hart. */
.option norvc
.section .text.init,"ax",@progbits
.global _start, tohost, fromhost
_start:
    la s0, shared
    li t0, 1
    li t1, 0x51
    bnez a0, reader
#if TEST == 1
    sd t1, 0(s0)
    fence w,w
    sd t0, 8(s0)
#elif TEST == 2
    sd t0, 0(s0)
    fence rw,rw
    ld s1, 8(s0)
#elif TEST == 3
    sd t1, 0(s0)
    addi t3, s0, 8
    amoadd.d.rl zero, t0, (t3)
#elif TEST == 4
    lr.d s1, (s0)
    fence r,w
    sd t0, 8(s0)
#else
#error select TEST
#endif
1:  ld t2, 24(s0)
    beqz t2, 1b
    fence r,rw
    ld t2, 16(s0)
#if TEST == 2
    or t2, t2, s1
    beqz t2, fail
#elif TEST == 4
    sc.d t3, t1, (s0)
    beqz t3, fail
    ld t3, 0(s0)
    bne t3, t0, fail
#else
    bne t2, t1, fail
#endif
    j finish
reader:
#if TEST == 2
    sd t0, 8(s0)
    fence rw,rw
    ld t2, 0(s0)
#elif TEST == 3
    addi t3, s0, 8
2:  amoadd.d.aq t2, zero, (t3)
    beqz t2, 2b
    ld t2, 0(s0)
#else
2:  ld t2, 8(s0)
    beqz t2, 2b
    fence r,rw
#if TEST == 1
    ld t2, 0(s0)
#else
    sd t0, 0(s0)
#endif
#endif
    sd t2, 16(s0)
    fence rw,w
    sd t0, 24(s0)
3:  j 3b
fail:
    li t0, 3
finish:
    la t3, tohost
    sd t0, 0(t3)
4:  j 4b
.section .tohost,"aw",@progbits
.balign 8
tohost: .dword 0
fromhost: .dword 0
.section .bss,"aw",@nobits
.balign 64
shared: .zero 32
