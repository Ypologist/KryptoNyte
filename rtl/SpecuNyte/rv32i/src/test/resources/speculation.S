    .option norvc
    .section .text.init,"ax",@progbits
    .globl rvtest_entry_point
rvtest_entry_point:
    lui     t0, %hi(scratch)
    addi    t0, t0, %lo(scratch)
    lui     t1, %hi(begin_signature)
    addi    t1, t1, %lo(begin_signature)

    # Same-row SW and LW share a wakeup. The load must obtain t0 through
    # the in-flight store bypass before the external write is acknowledged.
    sw      t0, 12(t0)
    lw      t3, 12(t0)
    bne     t3, t0, fail
    nop

    # Repeated architectural destinations and long loop reuse exercise PRF
    # allocation/reclamation while dependency chains remain live.
    addi    s0, x0, 0
    addi    s1, x0, 0
    addi    s2, x0, 80
    addi    s3, x0, 3
loop:
    addi    s0, s0, 1
    addi    s1, s1, 2
    addi    s3, s3, 1
    addi    s3, s3, -1             # WAW; restores loop invariant
    blt     s0, s2, loop           # taken repeatedly, final fall-through

    # RAW chain interleaved with WAR and WAW on a reused destination.
    addi    a0, x0, 7
    addi    a1, x0, 11
    add     a2, a0, a1             # 18
    addi    a0, x0, 99              # WAR relative to prior add, then WAW
    addi    a0, x0, 5
    add     a3, a2, a0             # 23
    addi    a4, a3, 2               # 25

    # Start from 0x11223344, then overlap byte and halfword stores.
    lui     t2, 0x11223
    addi    t2, t2, 0x344
    sw      t2, 0(t0)
    addi    t3, x0, 0xaa
    sb      t3, 1(t0)               # 0x1122aa44
    addi    t3, x0, 0xbe
    slli    t3, t3, 8
    ori     t3, t3, 0xef
    sh      t3, 2(t0)               # 0xbeefaa44
    addi    t3, x0, 0x7f
    sb      t3, 3(t0)               # 0x7fefaa44
    lw      s4, 0(t0)

    # Multiple stores to one word, plus an independent nonaliasing word.
    lui     t4, 0xa1b2c
    addi    t4, t4, 0x3d4
    sw      t4, 0(t0)
    lui     t5, 0x5
    addi    t5, t5, 0x566
    sh      t5, 0(t0)               # 0xa1b25566
    addi    t5, x0, 0x77
    sb      t5, 2(t0)               # 0xa1775566
    addi    t5, x0, 0x5a
    sw      t5, 4(t0)
    fence   rw, rw
    lw      s5, 0(t0)
    lw      s6, 4(t0)

    # Taken conditional branch must squash the store. A taken JAL then skips
    # a second store. Fall-through branch path performs the final store.
    addi    t6, x0, 1
    beq     t6, t6, branch_target
    sw      x0, 8(t0)               # wrong path; must not execute
branch_target:
    jal     x0, jump_target
    sw      x0, 8(t0)               # wrong path of taken jump
jump_target:
    addi    t3, x0, 0x66
    sw      t3, 8(t0)
    lw      s7, 8(t0)

    # x0 remains zero despite a nominal write; jumps/branches keep alternating.
    addi    x0, x0, 123
    addi    t3, x0, 1
    bne     t3, x0, branch_two
    sw      x0, 12(t0)              # wrong path
branch_two:
    jal     x0, after_jump_two
    sw      x0, 12(t0)              # wrong path of taken jump
after_jump_two:
    addi    s8, x0, 90

    sw      s0, 0(t1)               # 80
    sw      s1, 4(t1)               # 160
    sw      a2, 8(t1)               # 18
    sw      a4, 12(t1)              # 25
    sw      s4, 16(t1)              # 0x7fefaa44
    sw      s5, 20(t1)              # 0xa1775566
    sw      s6, 24(t1)              # 0x5a
    sw      s7, 28(t1)              # 0x66
    sw      x0, 32(t1)              # 0
    lw      t2, 8(t0)
    sw      t2, 36(t1)              # 0x66, wrong path stores absent
    sw      s8, 40(t1)              # finish marker

    lui     t0, %hi(tohost)
    addi    t0, t0, %lo(tohost)
    addi    t1, x0, 1
    sw      t1, 0(t0)
1:  jal     x0, 1b

fail:
    lui     t0, %hi(tohost)
    addi    t0, t0, %lo(tohost)
    addi    t1, x0, 3
    sw      t1, 0(t0)
    j       fail

    .section .tohost,"aw",@progbits
    .align 3
    .globl tohost
    .globl fromhost
tohost:   .dword 0
fromhost: .dword 0

    .section .data,"aw",@progbits
    .align 2
scratch: .word 0, 0, 0, 0
    .globl begin_signature
    .globl end_signature
begin_signature:
    .word 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0
end_signature:

# Expected RV32 signature words:
# 80, 160, 18, 25, 0x7fefaa44, 0xa1775566, 0x5a, 0x66, 0, 0x66, 90
