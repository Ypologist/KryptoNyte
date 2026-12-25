    .option norvc
    .section .text.init,"ax",@progbits
    .globl rvtest_entry_point
rvtest_entry_point:
    lui     s0, %hi(scratch)
    addi    s0, s0, %lo(scratch)
    lui     s1, %hi(begin_signature)
    addi    s1, s1, %lo(begin_signature)

    # Full word followed by overlapping narrower writes. Newest byte wins.
    lui     t0, 0x11223
    addi    t0, t0, 0x344
    sw      t0, 0(s0)
    addi    t1, x0, 0xaa
    sb      t1, 1(s0)
    addi    t1, x0, 0xbe
    slli    t1, t1, 8
    ori     t1, t1, 0xef
    sh      t1, 2(s0)
    addi    t1, x0, 0x7f
    sb      t1, 3(s0)
    lw      s2, 0(s0)              # 0x7fefaa44

    # Byte and halfword signed/unsigned extensions from explicit bit patterns.
    addi    t0, x0, -128
    sb      t0, 4(s0)
    lb      s3, 4(s0)              # 0xffffff80
    lbu     s4, 4(s0)              # 0x00000080
    addi    t0, x0, -2
    sh      t0, 6(s0)
    lh      s5, 6(s0)              # 0xfffffffe
    lhu     s6, 6(s0)              # 0x0000fffe

    # Partial stores update distinct portions and can be read through aliases.
    lui     t0, 0x12345
    addi    t0, t0, 0x678
    sw      t0, 8(s0)
    addi    t1, x0, 0x9a
    sb      t1, 9(s0)
    lbu     s7, 9(s0)
    lh      s8, 8(s0)              # byte alias produces signed 0xffff9a78
    addi    t1, x0, 0xbc
    slli    t1, t1, 8
    ori     t1, t1, 0xde
    sh      t1, 10(s0)
    lw      s9, 8(s0)              # bytes [78,9a,de,bc] => 0xbcde9a78
    lbu     s10, 11(s0)            # 0xbc

    # Independent address and load do not alias the overlapping word.
    lui     t0, 0x5a5a5
    addi    t0, t0, 0x123
    sw      t0, 16(s0)
    lw      s11, 16(s0)

    # Address and store data depend on a prior load and Zmmul operation.
    lw      t2, 16(s0)
    addi    t3, x0, 3
    mul     t4, t2, t3
    andi    t5, t4, 12
    add     t5, t5, s0
    sw      t4, 0(t5)
    lw      t6, 0(t5)
    addi    a0, x0, 0
    add     a1, t4, x0
    bne     t6, a1, fail
    addi    a0, x0, 1

    # Taken branch and jump each squash a store on their wrong path.
    beq     a0, a0, branch_target
    sw      x0, 20(s0)
branch_target:
    jal     x0, jump_target
    sw      x0, 20(s0)
jump_target:
    lw      a2, 20(s0)             # untouched zero

    # Repeated wrap across four byte lanes, with a final newest write per lane.
    addi    t0, x0, 0
    addi    t1, x0, 17
wrap_loop2:
    andi    t2, t0, 3
    add     t3, s0, t2
    addi    t4, t0, 0x40
    sb      t4, 24(t3)
    addi    t0, t0, 1
    blt     t0, t1, wrap_loop2
    lw      a3, 24(s0)             # bytes [0x50,0x4d,0x4e,0x4f] => 0x4f4e4d50

    sw      s2, 0(s1)
    sw      s3, 4(s1)
    sw      s4, 8(s1)
    sw      s5, 12(s1)
    sw      s6, 16(s1)
    sw      s7, 20(s1)
    sw      s8, 24(s1)
    sw      s9, 28(s1)
    sw      s10, 32(s1)
    sw      s11, 36(s1)
    sw      t4, 40(s1)             # final loop value: 0x50
    sw      a3, 44(s1)
    sw      a0, 48(s1)
    sw      a2, 52(s1)
    sw      x0, 56(s1)
    sw      x0, 60(s1)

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
2:  jal     x0, 2b

    .section .tohost,"aw",@progbits
    .align 3
    .globl tohost
    .globl fromhost
tohost:   .dword 0
fromhost: .dword 0

    .section .data,"aw",@progbits
    .align 2
scratch: .word 0, 0, 0, 0, 0, 0, 0, 0
    .globl begin_signature
    .globl end_signature
begin_signature:
    .word 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0
end_signature:

# Expected Spike rv32i_zmmul signature (16 words, 4-byte granularity):
# 7fefaa44 ffffff80 00000080 fffffffe
# 0000fffe 0000009a ffff9a78 bcde9a78
# 000000bc 5a5a5123 00000050 4f4e4d50
# 00000001 00000000 00000000 00000000
