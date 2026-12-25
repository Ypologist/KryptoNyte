# Licensed under the Solderpad Hardware License v 2.1
    .option norvc
    .section .text.init,"ax",@progbits
    .globl rvtest_entry_point
rvtest_entry_point:
    lui sp, 0x80020
    call dot
    la t0, tohost
    li t1, 1
    sw t1, 0(t0)
1:  j 1b
    .section .tohost,"aw",@progbits
    .balign 8
    .globl tohost, fromhost
tohost:   .dword 0
fromhost: .dword 0
    .section .data,"aw",@progbits
    .balign 4
    .globl begin_signature, end_signature
begin_signature:
    .zero 64
end_signature:
