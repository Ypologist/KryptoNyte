    .option norvc
    .section .text.init,"ax",@progbits
    .globl _start
_start:
    la sp, stack_top
    la t0, mtvec_handler
    csrw mtvec, t0

    /* Configure locked TOR code [0x80000000,0x80001000) as RX. */
    li t0, 0x80000000
    srli t0, t0, 2
    csrw pmpaddr0, t0
    li t0, 0x80001000
    srli t0, t0, 2
    csrw pmpaddr1, t0
    csrw pmpaddr2, zero
    li t0, 0x80002004
    srli t0, t0, 2
    csrw pmpaddr3, t0
    li t0, 0x80003000
    srli t0, t0, 2
    csrw pmpaddr4, t0

    /* Entry 1 locked TOR RX; entry 3 TOR RW; entry 4 NAPOT RW. */
    li t0, 0x1b0b008d00
    csrw pmpcfg0, t0

    /* Locked pmpaddr1 must ignore this attempted machine-mode update. */
    li t1, 0x80001800
    srli t1, t1, 2
    csrw pmpaddr1, t1
    csrr t2, pmpaddr1
    li t3, 0x80001000
    srli t3, t3, 2
    bne t2, t3, fail_machine

    csrr t1, mstatus
    li t2, ~(3 << 11)
    and t1, t1, t2
    csrw mstatus, t1            /* MPP=U */
    la t0, user_start
    csrw mepc, t0
    mret

mtvec_handler:
    csrr t0, mcause
    li t1, 8
    beq t0, t1, user_done
    csrr t1, mtval
    la t2, trap_count
    ld t3, 0(t2)
    li t4, 5
    li t5, 2
    bltu t3, t5, 1f
    li t4, 7
1:  bne t0, t4, fail_machine
    la t2, trap_cause
    sd t0, 0(t2)
    la t2, trap_value
    sd t1, 0(t2)
    addi t3, t3, 1
    la t2, trap_count
    sd t3, 0(t2)
    csrr t2, mepc
    addi t2, t2, 4
    csrw mepc, t2
    mret

user_done:
    la t0, trap_count
    ld t1, 0(t0)
    li t2, 3
    bne t1, t2, fail_machine
    la t0, tor_word
    lw t1, 0(t0)
    li t2, 0x5a
    bne t1, t2, fail_machine
    li t0, 1
    j report
fail_machine:
    li t0, 3
report:
    la t1, tohost
    sd t0, 0(t1)
1:  j 1b

    .section .text.user,"ax",@progbits
user_start:
    la t0, tor_word
    lw t1, 0(t0)                /* TOR R/W allowed */
    li t2, 0x11223344
    bne t1, t2, user_fail
    li t1, 0x55667788
    sw t1, 0(t0)                /* TOR store allowed */

    /* Address is in the final TOR granule, but the 8-byte span crosses top. */
    ld t1, 0(t0)                /* expected load access fault, cause 5 */

    /* NAPOT RW access and adjacent-byte denial. */
    la t0, napot_word
    li t1, 0x123456789abcdef
    sd t1, 0(t0)
    ld t2, 0(t0)
    bne t1, t2, user_fail
    la s2, _start
    lbu t2, 8(t0)               /* outside NAPOT, expected cause 5 */

    /* A store into code is denied (locked TOR region is RX). */
    sb zero, 0(s2)              /* expected store access fault, cause 7 */

    /* Success marker consumed by the machine-mode ecall handler. */
    la t0, tor_word
    li t1, 0x5a
    sw t1, 0(t0)
    ecall
user_fail:
    li t0, 0xdead
    la t1, tor_word
    sw t0, 0(t1)
    ecall
    .section .pmpdata,"aw",@progbits
    .balign 8
    .globl tor_word
tor_word: .word 0x11223344
    .word 0
    .section .napot,"aw",@progbits
    .balign 8
    .globl napot_word
napot_word: .dword 0
    .section .bss,"aw",@nobits
    .balign 8
    .globl result, trap_cause, trap_value, trap_count
result: .zero 8
trap_cause: .zero 8
trap_value: .zero 8
trap_count: .zero 8
    .section .tohost,"aw",@progbits
    .balign 8
    .globl tohost, fromhost
tohost: .dword 0
fromhost: .dword 0
