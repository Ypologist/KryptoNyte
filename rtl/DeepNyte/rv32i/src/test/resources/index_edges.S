# Licensed under the Solderpad Hardware License v 2.1
# One folded halfword behind a store, then a cross-packet pair and exclusions.
    .option norvc
    .option norelax
    .section .text.init,"ax",@progbits
    .globl rvtest_entry_point
rvtest_entry_point:
    la s0, data
    li s1, 2
    li s2, 0x80050009
    j packet
packet:
    sw s2, 0(s0)
    add t0, s0, s1
    lh t1, 0(t0)           # signed halfword at byte two
    add t2, s0, s1
    lhu t3, 0(t2)          # starts the next packet
    add t4, s0, zero
    lw t5, 0(t4)           # zero source
    add t4, s0, s1
    lhu zero, 0(t4)        # zero destination
    add t4, s0, s1
    lhu t6, -2(t4)         # nonzero displacement
    add t4, s0, s1
    lw a0, 0(s0)           # unrelated base
    j enter
    add t4, s0, s1         # never retires
enter:
    lhu a1, 0(t4)          # entry at second word
    add a2, t1, t3         # -32763 + 32773
    add a2, a2, t6
    sub a3, a0, t5
    sub a4, a1, t3
    sub a5, t0, t2
    addi a2, a2, -19
    or a2, a2, a3
    or a2, a2, a4
    or a2, a2, a5
    sw t1, begin_signature, t2
    sw t3, begin_signature+4, t2
    sw t6, begin_signature+8, t2
    sw a2, begin_signature+12, t2
    snez t1, a2
    slli t1, t1, 1
    addi t1, t1, 1
    sw t1, tohost, t2
1:  j 1b

    .section .tohost,"aw",@progbits
    .globl tohost, fromhost
    .balign 8
tohost:   .dword 0
fromhost: .dword 0
    .section .data
    .globl begin_signature, end_signature
    .balign 16
begin_signature: .word 0, 0, 0, 0
end_signature:
data: .word 0
