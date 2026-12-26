# Licensed under the Solderpad Hardware License v 2.1
    .option norvc
    .section .text.init,"ax",@progbits
    .globl rvtest_entry_point
rvtest_entry_point:
    lui     gp, %hi(begin_signature)
    addi    gp, gp, %lo(begin_signature)
    lui     s4, %hi(scratch)
    addi    s4, s4, %lo(scratch)
    lui     s0, %hi(chain_even)
    addi    s0, s0, %lo(chain_even)
    lui     s1, %hi(chain_odd)
    addi    s1, s1, %lo(chain_odd)

    # Alternate lanes in each four-instruction row. Both pointers
    # change after every load. A stale bypass addresses the wrong word.
chains:
    lw      s2, 0(s0)
    lw      s3, 0(s1)
    .rept   3
    lw      s2, 0(s2)
    lw      s3, 0(s3)
    .endr
    add     s5, s2, s3
    addi    s6, s5, 1
    bne     s2, s3, distinct
    sw      zero, 0(s0)
    ebreak
distinct:
    # Load to short integer, store, multiply and a taken branch.
    lui     t0, %hi(values)
    addi    t0, t0, %lo(values)
    lw      t1, 0(t0)
    addi    t2, t1, 7
    lw      t3, 4(t0)
    sw      t3, 0(s4)
    addi    t4, zero, 9
    mul     t5, t3, t4
    bne     t5, zero, load_branch_ok
    sw      zero, 0(s1)
    ebreak
load_branch_ok:

    # Byte then halfword stores alias a previous word; load must see merged lanes.
    lui     t6, 0x11223
    addi    t6, t6, 0x344
    sw      t6, 0(s4)
    addi    a0, zero, 0x55
    sb      a0, 1(s4)
    addi    a0, zero, 0x667
    sh      a0, 2(s4)
    addi    a0, zero, 0xaa
    sb      a0, 1(s4)
    lw      a1, 0(s4)

    sw      s2, 0(gp)
    sw      s3, 4(gp)
    sw      t2, 8(gp)
    sw      t5, 12(gp)
    sw      a1, 16(gp)
    sw      s6, 20(gp)
    lw      a2, 0(s0)
    lw      a3, 0(s1)
    lw      a4, 0(a2)
    lw      a5, 0(a3)
    lw      a6, 0(a4)
    lw      a7, 0(a5)
    lw      s7, 0(a6)
    lw      s8, 0(a7)
    xor     s9, s7, s8
    sw      s9, 24(gp)
    lui     t0, %hi(tohost)
    addi    t0, t0, %lo(tohost)
    addi    t1, zero, 1
    sw      t1, 0(t0)
1:  jal     zero, 1b

    .section .tohost,"aw",@progbits
    .align 3
    .globl tohost
    .globl fromhost
tohost: .dword 0
fromhost: .dword 0
    .section .data,"aw",@progbits
    .balign 16
chain_even: .word even_1
    .word 0xeeee0001
even_1: .word even_2
    .word 0xeeee0002
even_2: .word even_3
    .word 0xeeee0003
even_3: .word 0x13572468
    .word 0xeeee0004
    .balign 16
    .word 0xdddd0000
chain_odd: .word odd_1
odd_1: .word odd_2
    .word 0xdddd0002
odd_2: .word odd_3
    .word 0xdddd0004
odd_3: .word 0x24681357
    .word 0xdddd0006
values: .word 0x10203040, 0x12345
scratch: .word 0
    .globl begin_signature
    .globl end_signature
begin_signature: .space 28
end_signature:
