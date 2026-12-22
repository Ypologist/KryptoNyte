    .option norvc
    .section .text.init,"ax",@progbits
    .globl rvtest_entry_point
rvtest_entry_point:
    # Scratch memory and signature use explicit base registers; no stack is required.
    lui     t0, %hi(pair_scratch)
    addi    t0, t0, %lo(pair_scratch)
    lui     t1, %hi(begin_signature)
    addi    t1, t1, %lo(begin_signature)

    # Independent instructions, then an adjacent RAW dependency.
    addi    s0, x0, 11
    addi    s1, x0, 13
    add     t2, s0, s1
    sw      t2, 0(t1)              # signature[0] = 24
    addi    s2, x0, 7
    addi    s3, s2, 5              # RAW; signature[1] = 12
    sw      s3, 4(t1)

    # Two writes to the same destination, followed by a WAR pattern.
    addi    s4, x0, 1
    addi    s4, x0, 9              # WAW; younger write must win
    sw      s4, 8(t1)              # signature[2] = 9
    addi    s5, x0, 4              # older read of s5 precedes younger write
    addi    s6, x0, 3
    add     s7, s5, s6             # signature[3] = 7
    addi    s5, x0, 99             # WAR destination write must not affect s7
    sw      s7, 12(t1)

    # Writes to x0 are discarded; next instruction must see zero.
    addi    x0, x0, 99
    addi    s8, x0, 6
    sw      s8, 16(t1)             # signature[4] = 6

    # Adjacent producer/consumer for distance-one forwarding.
    addi    a0, x0, 20
    addi    a1, a0, 2
    sw      a1, 20(t1)             # signature[5] = 22

    # Consecutive store/load, then a load-use consumer.
    addi    t2, x0, 53
    sw      t2, 0(t0)
    lw      t3, 0(t0)
    addi    t4, t3, 1
    sw      t4, 24(t1)             # signature[6] = 54

    # Taken branch must squash the store in its shadow path.
    addi    t5, x0, 1
    beq     t5, t5, branch_target
    sw      x0, 0(t1)             # must not execute
branch_target:
    addi    t6, x0, 1
    sw      t6, 28(t1)             # signature[7] = 1

    # JALR must skip this store and land on an aligned target.
    lui     t5, %hi(jalr_target)
    addi    t5, t5, %lo(jalr_target)
    jalr    x0, 0(t5)
    sw      x0, 4(t1)             # must not execute
jalr_target:
    addi    t6, x0, 2
    sw      t6, 32(t1)             # signature[8] = 2

    # Final signature word confirms execution reached the end.
    addi    t6, x0, 0x5a
    sw      t6, 36(t1)             # signature[9] = 90

    lui     t0, %hi(tohost)
    addi    t0, t0, %lo(tohost)
    addi    t1, x0, 1
    sw      t1, 0(t0)
1:
    jal     x0, 1b

    .section .tohost,"aw",@progbits
    .align 3
    .globl tohost
tohost:
    .dword 0
    .globl fromhost
fromhost:
    .dword 0

    .section .data,"aw",@progbits
    .align 2
pair_scratch:
    .word 0

    .section .data,"aw",@progbits
    .align 2
    .globl begin_signature
begin_signature:
    .word 0, 0, 0, 0, 0, 0, 0, 0, 0, 0
    .globl end_signature
end_signature:

# Expected begin_signature words after the test:
#   24, 12, 9, 7, 6, 22, 54, 1, 2, 90
