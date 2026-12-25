    .option norvc
    .section .text.init,"ax",@progbits
    .globl rvtest_entry_point
rvtest_entry_point:
    lui     t0, %hi(stress_scratch)
    addi    t0, t0, %lo(stress_scratch)
    lui     t1, %hi(begin_signature)
    addi    t1, t1, %lo(begin_signature)

    # Four independent instructions followed by clustered dependent arithmetic.
    addi    s0, x0, 17
    addi    s1, x0, 29
    addi    s2, x0, 41
    addi    s3, x0, 53
    add     s4, s0, s1
    add     s5, s2, s3
    add     s6, s4, s5
    sw      s6, 0(t1)              # 140

    # Mixed-distance RAW: consumer is separated by three independent ops.
    addi    a0, x0, 31
    addi    a1, x0, 7
    addi    a2, x0, 8
    addi    a3, x0, 9
    addi    a4, a0, 11
    sw      a4, 4(t1)              # 42

    # WAW at distance three: the last writer supplies the recorded value.
    addi    s7, x0, 3
    addi    s8, x0, 10
    addi    s9, x0, 12
    addi    s7, x0, 77
    sw      s7, 8(t1)              # 77

    # Signed and unsigned byte/halfword loads, plus byte stores.
    addi    t2, t0, 0               # aligned scratch base
    addi    t3, x0, -128
    sb      t3, 0(t2)
    addi    t3, x0, -1
    sb      t3, 1(t2)
    addi    t3, x0, 127
    sb      t3, 2(t2)
    addi    t3, x0, 1
    sb      t3, 3(t2)
    lb      t4, 0(t2)
    lbu     t5, 0(t2)
    lb      t6, 1(t2)
    lbu     a5, 1(t2)
    sw      t4, 12(t1)             # -128
    sw      t5, 16(t1)             # 128
    sw      t6, 20(t1)             # -1
    sw      a5, 24(t1)             # 255
    lh      a6, 0(t2)              # 0xFFFFFF80
    lhu     a7, 0(t2)              # 0xFF80
    sw      a6, 28(t1)             # -128
    sw      a7, 32(t1)             # 65408

    # Taken branch squashes wrong-path byte store; untaken branch executes fall-through.
    addi    t3, x0, 1
    beq     t3, t3, taken_target
    sb      x0, 2(t2)
taken_target:
    lbu     t4, 2(t2)
    sw      t4, 36(t1)             # 127, preserved by taken branch
    bne     t3, t3, untaken_target
    sb      x0, 2(t2)
untaken_target:
    lbu     t4, 2(t2)
    sw      t4, 40(t1)             # 0, fall-through store ran

    # Finish marker.
    addi    t4, x0, 90
    sw      t4, 44(t1)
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
stress_scratch: .word 0
    .globl begin_signature
    .globl end_signature
begin_signature:
    .word 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0
end_signature:

# Expected begin_signature words (RV32 values):
# 140, 42, 77, 0xffffff80, 128, 0xffffffff, 255,
# 0xffffff80, 65408, 127, 0, 90
