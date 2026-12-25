# Licensed under the Solderpad Hardware License v 2.1
# Two dependent address/load pairs fit in one packet on each loop entry.
    .option norvc
    .option norelax
    .section .text.init,"ax",@progbits
    .globl rvtest_entry_point
rvtest_entry_point:
    la s0, ring
    li s1, 0
    li s2, 128
    li s3, 0
    j loop
    .balign 16
loop:
    add t0, s0, s1
    lw t0, 0(t0)
    add t1, s0, t0
    lw s1, 0(t1)
    add s3, s3, s1
    addi s2, s2, -1
    bnez s2, loop

    # Four tours through even offsets 8,16,...,248,0.
    li t0, 15872
    sw s3, begin_signature, t2
    sub t1, s3, t0
    snez t1, t1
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
ring:
    .set offset, 4
    .rept 64
    .word offset & 255
    .set offset, offset+4
    .endr
