    .option norvc
    .section .text.init,"ax",@progbits
    .globl rvtest_entry_point
rvtest_entry_point:
    lui     t0, %hi(rob_data)
    addi    t0, t0, %lo(rob_data)
    lui     t1, %hi(begin_signature)
    addi    t1, t1, %lo(begin_signature)

    # A load-dependent instruction waits behind the load. While it is waiting,
    # several younger instructions write the same architectural destination.
    # The final value (17) must win despite ROB tag reuse.
    lw      s0, 0(t0)              # rob_data[0] = 7
    addi    s1, s0, 5              # load consumer = 12
    addi    s3, x0, 1
    addi    s3, x0, 2              # repeated WAW
    addi    s3, x0, 17             # final WAW value

    # Independent arithmetic can make progress around the load dependency.
    addi    s2, x0, 19
    addi    s4, x0, 23
    add     s5, s2, s4             # 42

    # Exercise repeated four-entry ROB tag wrap with a taken backward branch.
    addi    s6, x0, 0
    addi    s7, x0, 3
loop:
    addi    s6, s6, 1
    blt     s6, s7, loop

    # Ordered writes to one aligned word; the final read must observe the
    # youngest store (0x33), with no younger memory operation bypassing it.
    addi    t2, x0, 0x11
    sw      t2, 4(t0)
    addi    t2, x0, 0x22
    sw      t2, 4(t0)
    addi    t2, x0, 0x33
    sw      t2, 4(t0)
    lw      s8, 4(t0)

    sw      s1, 0(t1)              # signature[0] = 12
    sw      s3, 4(t1)              # signature[1] = 17
    sw      s5, 8(t1)              # signature[2] = 42
    sw      s6, 12(t1)             # signature[3] = 3
    sw      s8, 16(t1)             # signature[4] = 0x33

    # Terminal marker also confirms all preceding signature stores completed.
    addi    t2, x0, 0x5a
    sw      t2, 20(t1)             # signature[5] = 90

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
rob_data:
    .word 7
    .word 0

    .align 2
    .globl begin_signature
begin_signature:
    .word 0, 0, 0, 0, 0, 0
    .globl end_signature
end_signature:

# Expected begin_signature words after the test:
#   12, 17, 42, 3, 0x33, 90
