    .option norvc
    .section .text.init,"ax",@progbits
    .globl _start
_start:
    la t0, m_trap
    csrw mtvec, t0
    /* Two identical NAPOT grants initially cover 256 MiB of RAM. */
    li t0, 0x21ffffff
    csrw pmpaddr0, t0
    csrw pmpaddr1, t0
    li t0, 0x1f1f
    csrw pmpcfg0, t0
    sfence.vma
    csrr t0, mstatus
    li t1, ~(3 << 11)
    and t0, t0, t1
    li t1, (1 << 11)            /* MPP=S, translation remains bare. */
    or t0, t0, t1
    csrw mstatus, t0
    la t0, s_start
    csrw mepc, t0
    mret

m_trap:
    csrr t0, mcause
    li t1, 9                    /* S-mode ecall */
    beq t0, t1, m_ecall
    li t1, 7                    /* S-mode store/AMO access fault */
    bne t0, t1, fail
    /* Check the precise faulting instruction, target and both words. */
    la t0, deny_store
    csrr t1, mepc
    bne t0, t1, fail
    la t0, protected_word
    csrr t1, mtval
    bne t0, t1, fail
    lw t1, 0(t0)
    li t2, 0x11223344
    bne t1, t2, fail
    la t0, adjacent_word
    lw t1, 0(t0)
    li t2, 0x55667788
    bne t1, t2, fail
    la t0, phase
    ld t1, 0(t0)
    li t2, 1
    bne t1, t2, fail
    /* Skip only the faulting store; the adjacent younger store follows. */
    csrr t0, mepc
    addi t0, t0, 4
    csrw mepc, t0
    mret

m_ecall:
    la t0, phase
    ld t1, 0(t0)
    beqz t1, first_ecall
    li t2, 1
    beq t1, t2, second_ecall
    li t2, 2
    beq t1, t2, final_ecall
    j fail
first_ecall:
    /* Confirm older allowed store, then tighten first-match entry 0 to R. */
    la t0, protected_word
    lw t1, 0(t0)
    li t2, 0x11223344
    bne t1, t2, fail
    srli t0, t0, 2
    csrw pmpaddr0, t0           /* Entry 0 now covers just eight bytes. */
    li t0, 0x1f19               /* entry 0 R, entry 1 still RWX */
    csrw pmpcfg0, t0
    sfence.vma
    la t0, phase
    li t1, 1
    sd t1, 0(t0)
    csrr t0, mepc
    addi t0, t0, 4
    csrw mepc, t0
    mret
second_ecall:
    /* Younger store retired only after return from the precise fault. */
    la t0, adjacent_word
    lwu t1, 0(t0)
    li t2, 0xaabbccdd
    bne t1, t2, fail
    li t0, 0x21ffffff
    csrw pmpaddr0, t0
    li t0, 0x1f1f               /* Restore the full first grant. */
    csrw pmpcfg0, t0
    sfence.vma
    la t0, phase
    li t1, 2
    sd t1, 0(t0)
    la t0, s_repeat
    csrw mepc, t0
    mret
final_ecall:
    la t0, protected_word
    lw t1, 0(t0)
    li t2, 0x13579bdf
    bne t1, t2, fail
    la t0, adjacent_word
    lw t1, 0(t0)
    li t2, 0x2468ace0
    bne t1, t2, fail
    li t0, 1
    j report
fail:
    li t0, 3
report:
    la t1, tohost
    sd t0, 0(t1)
1:  j 1b

    .section .text.user,"ax",@progbits
s_start:
    .rept 16
    addi s0, x0, 1
    .endr
    la t0, protected_word
    li t1, 0x11223344
    sw t1, 0(t0)                /* Allowed before the CSR boundary. */
    ecall
    la t0, protected_word
    li t1, 0xdeadbeef
deny_store:
    sw t1, 0(t0)                /* Expected cause 7 at this PC. */
    la t0, adjacent_word
    li t1, 0xaabbccdd
    sw t1, 0(t0)                /* Younger store must not retire early. */
    ecall
s_repeat:
    .rept 16
    addi s0, x0, 1
    .endr
    la t0, protected_word
    li t1, 0x13579bdf
    sw t1, 0(t0)                /* Allowed after RWX restoration. */
    la t0, adjacent_word
    li t1, 0x2468ace0
    sw t1, 0(t0)
    ecall

    .section .data,"aw",@progbits
    .balign 8
    .globl protected_word
protected_word: .word 0x01020304
    .balign 8
    .globl adjacent_word
adjacent_word: .word 0x55667788
    .section .bss,"aw",@nobits
    .balign 8
    .globl phase
phase: .zero 8
    .section .tohost,"aw",@progbits
    .balign 8
    .globl tohost, fromhost
tohost: .dword 0
fromhost: .dword 0
