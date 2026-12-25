# Licensed under the Solderpad Hardware License v 2.1
# Directed positive-path checks for adjacent LUI/AUIPC + JALR pairs.
    .option norvc
    .option norelax
    .section .text.init,"ax",@progbits
    .globl rvtest_entry_point
rvtest_entry_point:
    lui     s2, %hi(begin_signature)
    addi    s2, s2, %lo(begin_signature)
    # No correct-path operation after this point may touch the canary.
    li      t1, 0x12345678
    sw      t1, 36(s2)

    # LUI/JALR where x1 is base, rd and link destination. The label+1
    # address verifies JALR clears bit zero. The target consumes the link.
    lui     x1, %hi(lui_x1_target+1)
    jalr    x1, %lo(lui_x1_target+1)(x1)
    sw      x0, 36(s2)              # wrong path
lui_x1_target:
    addi    t1, x1, 0
    sw      t1, 0(s2)              # link is PC of JALR + 4

    # Same base=rd=link pattern with x5.
    lui     x5, %hi(lui_x5_target+1)
    jalr    x5, %lo(lui_x5_target+1)(x5)
    sw      x0, 36(s2)              # wrong path
lui_x5_target:
    addi    t1, x5, 0
    sw      t1, 4(s2)

    # AUIPC/JALR pair, x1 link.
.Lauipc_x1:
    auipc   x1, %pcrel_hi(auipc_x1_target+1)
    jalr    x1, %pcrel_lo(.Lauipc_x1)(x1)
    sw      x0, 36(s2)              # wrong path
auipc_x1_target:
    addi    t1, x1, 0
    sw      t1, 8(s2)

    # AUIPC/JALR pair, x5 link and odd target address.
.Lauipc_x5:
    auipc   x5, %pcrel_hi(auipc_x5_target+1)
    jalr    x5, %pcrel_lo(.Lauipc_x5)(x5)
    sw      x0, 36(s2)             # wrong path
auipc_x5_target:
    addi    t1, x5, 0
    sw      t1, 12(s2)

    # Mismatched LUI destination and JALR base: the LUI is unrelated, while
    # x8 holds the rounded upper part and the JALR adds the signed low part.
    lui     x8, %hi(mismatch_target)
    lui     x1, 0x12345
    jalr    x1, %lo(mismatch_target)(x8)
    sw      x0, 36(s2)             # wrong path
mismatch_target:
    addi    t1, x1, 0
    sw      t1, 16(s2)

    # Direct entry at a JALR: the preceding LUI is skipped. x5 is prepared
    # independently and points to direct_target.
    lui     x5, %hi(direct_target+1)
    addi    x5, x5, %lo(direct_target+1)
    jal     x0, direct_jalr
    lui     x5, 0x54321             # must be skipped
direct_jalr:
    jalr    x5, 0(x5)
    sw      x0, 36(s2)             # wrong path
direct_target:
    addi    t1, x5, 0
    sw      t1, 20(s2)

    # The direct jump starts a fresh four-word fetch. Its last lane
    # has the producer. The next packet starts with the JALR.
    j       packet
    .balign 16
packet:
    addi    x0, x0, 0
    addi    x0, x0, 0
    addi    x0, x0, 0
fetch_edge_pair:
    lui     x1, %hi(edge_target+1)
    jalr    x1, %lo(edge_target+1)(x1)
    sw      x0, 36(s2)             # wrong path
edge_target:
    addi    t1, x1, 0
    sw      t1, 24(s2)

    # Final completion marker.
    addi    t1, x0, 0x5a
    sw      t1, 28(s2)
    # Signed low 12-bit immediate: target is at 0x80000900, so %lo is
    # negative and the adjusted upper immediate carries into the LUI.
    lui     x1, %hi(signed_far_target+1)
    jalr    x1, %lo(signed_far_target+1)(x1)
    sw      x0, 36(s2)             # wrong path

    .org 0x900
signed_far_target:
    addi    t1, x1, 0
    sw      t1, 32(s2)
    jal     x0, signed_done

    .org 0x910
signed_done:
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
    .globl begin_signature
    .globl end_signature
begin_signature:
    .zero 48
end_signature:
