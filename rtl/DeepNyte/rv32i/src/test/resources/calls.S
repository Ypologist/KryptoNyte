# Licensed under the Solderpad Hardware License v 2.1
# Four calls per iteration. Link this same object twice to isolate relaxation.
    .option norvc
    .option relax
    .section .text.init,"ax",@progbits
    .globl rvtest_entry_point
rvtest_entry_point:
    li s0, 256
    li s1, 0
    j loop
one:
    addi s1, s1, 1
    ret
two:
    addi s1, s1, 2
    jr t0
four:
    addi s1, s1, 4
    ret
eight:
    addi s1, s1, 8
    jr t0
loop:
    call one
    call t0, two
    # Absolute forms. JALR clears bit 0 of each address.
    lui ra, %hi(four+1)
    jalr ra, %lo(four+1)(ra)
    lui t0, %hi(eight+1)
    jalr t0, %lo(eight+1)(t0)
    addi s0, s0, -1
    bnez s0, loop
    li t1, 3840
    sub t1, t1, s1
    snez t1, t1
    slli t1, t1, 1
    addi t1, t1, 1
    sw s1, begin_signature, t2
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
