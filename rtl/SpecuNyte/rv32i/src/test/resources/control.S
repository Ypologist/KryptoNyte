# Licensed under the Solderpad Hardware License v 2.1
    .option norvc
    .section .text.init,"ax",@progbits
    .globl rvtest_entry_point
rvtest_entry_point:
    lui     t0, %hi(control_scratch)
    addi    t0, t0, %lo(control_scratch)
    lui     t1, %hi(begin_signature)
    addi    t1, t1, %lo(begin_signature)

    # This first load waits on memory. In each following fetch pair, the even
    # lane ALU depends on the load and the odd lane depends on that ALU. When
    # the load returns, three even-lane operations become ready together while
    # their odd-lane consumers remain blocked. The shared source and distinct
    # destinations make the candidates independent of one another.
    lw      s0, 0(t0)               # row 0, even: delayed producer
    addi    s4, s0, 1               # row 0, odd: blocked consumer
    addi    s1, s0, 3               # row 1, even: simultaneous wake candidate
    addi    s5, s1, 5               # row 1, odd: blocked consumer
    xori    s2, s0, 0x55            # row 2, even: simultaneous wake candidate
    addi    s6, s2, 7               # row 2, odd: blocked consumer
    ori     s3, s0, 0x80            # row 3, even: simultaneous wake candidate
    addi    s7, s3, 9               # row 3, odd: blocked consumer

    sw      s1, 0(t1)               # 0x1234567b
    sw      s2, 4(t1)               # 0x1234562d
    sw      s3, 8(t1)               # 0x123456f8
    sw      s4, 12(t1)              # 0x12345679
    sw      s5, 16(t1)              # 0x12345680
    sw      s6, 20(t1)              # 0x12345634
    sw      s7, 24(t1)              # 0x12345701

    # A second load feeds a dependent branch. Both the taken branch and the
    # following JAL have wrong-path signature writes that must be squashed.
    lw      t2, 4(t0)               # 0x2a
    addi    t3, t2, 0               # load-use dependency
    addi    t4, x0, 0x2a
    beq     t3, t4, load_branch_target
    addi    t5, x0, 0x11
    sw      t5, 28(t1)              # wrong path of taken branch
load_branch_target:
    addi    t5, x0, 0x22
    bne     t3, x0, branch_two_target
    sw      t5, 32(t1)              # wrong path of second taken branch
branch_two_target:
    jal     x0, jump_target
    sw      t5, 36(t1)              # wrong path of taken JAL
jump_target:
    addi    t5, x0, 0x6d
    sw      t5, 28(t1)              # distinctive branch/recovery marker
    addi    t5, x0, 0x4b
    sw      t5, 32(t1)              # JAL target marker
    addi    t5, x0, 0x5a
    sw      t5, 36(t1)              # completion marker

    lui     t0, %hi(tohost)
    addi    t0, t0, %lo(tohost)
    addi    t1, x0, 1
    sw      t1, 0(t0)
1:  jal     x0, 1b

    .section .tohost,"aw",@progbits
    .align 3
    .globl tohost
    .globl fromhost
tohost:   .dword 0
fromhost: .dword 0

    .section .data,"aw",@progbits
    .align 2
control_scratch:
    .word 0x12345678, 0x0000002a
    .globl begin_signature
    .globl end_signature
begin_signature:
    .word 0, 0, 0, 0, 0, 0, 0, 0, 0, 0
end_signature:

# Expected RV32 signature words:
# 0x1234567b, 0x1234562d, 0x123456f8, 0x12345679,
# 0x12345680, 0x12345634, 0x12345701, 0x6d, 0x4b, 0x5a
