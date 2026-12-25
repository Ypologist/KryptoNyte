# Licensed under the Solderpad Hardware License v 2.1
# Dense indexed-load stream, six adjacent address/load pairs per record.
    .option norvc
    .option norelax
    .section .text.init,"ax",@progbits
    .globl rvtest_entry_point
rvtest_entry_point:
    la s0, records
    li s1, 0                  # byte offset, advances one 8-byte record
    li s2, 128
    li s3, 0                  # checksum
    la s4, records+1
    la s5, records+2
    la s6, records+4
    .balign 16
loop:
    add t0, s0, s1
    lb  t0, 0(t0)              # same destination, consumed immediately below
    add s3, s3, t0
    add t0, s0, s1
    lb  t1, 0(t0)
    add s3, s3, t1
    add t0, s4, s1
    lbu t1, 0(t0)
    add s3, s3, t1
    add t0, s5, s1
    lh  t1, 0(t0)
    add s3, s3, t1
    add t0, s6, s1
    lhu t1, 0(t0)
    add s3, s3, t1
    add t0, s6, s1
    lw  t1, 0(t0)
    add s3, s3, t1
    addi s1, s1, 8
    addi s2, s2, -1
    bnez s2, loop

    # LHU reads 0xfffd. The high word half increments once per record.
    li t0, 0x3ac07780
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
    .balign 4
records:
    .set high, 0x1234
    .rept 128
    .byte 0xfd, 0xfd, 0xfe, 0xff
    .word (high << 16) + 0xfffd
    .set high, high+1
    .endr
