    .option norvc
    .section .text.init,"ax",@progbits
    .globl rvtest_entry_point
rvtest_entry_point:
    lui     s0, %hi(words)
    addi    s0, s0, %lo(words)
    lui     s1, %hi(scratch)
    addi    s1, s1, %lo(scratch)
    lui     gp, %hi(begin_signature)
    addi    gp, gp, %lo(begin_signature)

    # Fixed-length chains and streams. Check all retired operands as
    # well as the final signature. NOPs separate the measurement regions.
    addi    a0, zero, 0
    .balign 16
integer_begin:
    .rept 128
    addi    a0, a0, 1
    .endr
integer_end:
    sw      a0, 144(gp)
#ifdef ISOLATE_READS
    # Additional diagnostic only. Put the preceding signature store
    # beyond the largest live window before measuring both read paths.
    .rept   128
    nop
    .endr
#endif
    .rept 24
    nop
    .endr

    # Both reads must work when every address has bit two clear.
    .balign 16
even_begin:
    .rept 32
    lw      a0, 0(s0)
    lw      a1, 8(s0)
    lw      a2, 16(s0)
    lw      a3, 24(s0)
    .endr
even_end:
    .rept 24
    nop
    .endr
striped_begin:
    .rept 32
    lw      a0, 0(s0)
    lw      a1, 4(s0)
    lw      a2, 8(s0)
    lw      a3, 12(s0)
    .endr
striped_end:
    .rept 24
    nop
    .endr
    # Restrict both loads to even issue banks so only port zero can serve.
cluster_begin:
    .rept 64
    lw      a0, 0(s0)
    nop
    lw      a2, 4(s0)
    nop
    .endr
cluster_end:
    # Data ready, unknown store base, then a true alias.
    lui     t3, %hi(scratch_pointer)
    addi    t3, t3, %lo(scratch_pointer)
    addi    t1, zero, 91
    lw      t2, 0(t3)
    sw      t1, 4(t2)
    lw      a3, 4(s1)
    sw      a3, 148(gp)

    # A long dependent integer chain, followed by independent ALU work.
    .globl alu_chain_begin
alu_chain_begin:
    addi    t0, x0, 1
    addi    t0, t0, 3
    addi    t0, t0, 5
    addi    t0, t0, 7
    addi    t0, t0, 9
    addi    t0, t0, 11
    addi    t0, t0, 13
    addi    t0, t0, 15
    addi    t0, t0, 17
    addi    t0, t0, 19
    addi    t0, t0, 21
    addi    t0, t0, 23
    addi    t0, t0, 25
    addi    t0, t0, 27
    addi    t0, t0, 29
    addi    t0, t0, 31
    addi    t0, t0, 33
    addi    t0, t0, 35
    addi    t0, t0, 37
    addi    t0, t0, 39
    addi    t1, x0, 0x123
    addi    t2, x0, 0x321
    add     t3, t1, t2
    xor     t4, t1, t2
    and     t5, t1, t2
    or      t6, t1, t2
    slli    a0, t1, 3
    srl     a1, a0, t2
    sra     a2, a0, t1
    sltu    a3, t1, t2
    sw      t0, 108(gp)
    sw      t3, 112(gp)
    sw      t4, 116(gp)
    sw      t5, 120(gp)
    sw      t6, 124(gp)
    sw      a0, 128(gp)
    sw      a1, 132(gp)
    sw      a2, 136(gp)
    sw      a3, 140(gp)
    .globl alu_chain_end
alu_chain_end:

    # Independent LW stream alternates address bit 2; second stream keeps it set.
    .globl alternating_bank_loads_begin
alternating_bank_loads_begin:
    lw      s2, 0(s0)
    lw      s3, 12(s0)
    lw      s4, 8(s0)
    lw      s5, 4(s0)
    lw      s6, 16(s0)
    lw      s7, 28(s0)
    lw      s8, 24(s0)
    lw      s9, 20(s0)
    .globl alternating_bank_loads_end
alternating_bank_loads_end:
    .globl same_bank_loads_begin
same_bank_loads_begin:
    lw      s10, 4(s0)
    lw      s11, 12(s0)
    lw      a4, 20(s0)
    lw      a5, 28(s0)
    .globl same_bank_loads_end
same_bank_loads_end:

    # Pointer dependency chain: every loaded pointer is the next LW address.
    .globl pointer_dependency_begin
pointer_dependency_begin:
    lui     t0, %hi(pointer0)
    addi    t0, t0, %lo(pointer0)
    lw      t0, 0(t0)
    lw      t0, 0(t0)
    lw      t0, 0(t0)
    lw      t0, 0(t0)
    .globl pointer_dependency_end
pointer_dependency_end:

    # Several old stores overlap; the last partial writers determine the word.
    .globl partial_store_youngest_begin
partial_store_youngest_begin:
    lui     t1, 0x11223
    addi    t1, t1, 0x344
    sw      t1, 0(s1)
    addi    t2, x0, 0x55
    sb      t2, 1(s1)
    addi    t2, x0, 0x667
    sh      t2, 2(s1)
    addi    t2, x0, 0xaa
    sb      t2, 1(s1)
    lw      a6, 0(s1)
    .globl partial_store_youngest_end
partial_store_youngest_end:

    # A load and MUL delay store data, with an older partially overlapping store.
    .globl mul_delayed_store_begin
mul_delayed_store_begin:
    lui     t3, %hi(words)
    addi    t3, t3, %lo(words)
    lw      t4, 32(t3)
    addi    t5, x0, 3
    mul     t6, t4, t5
    sh      t5, 10(s1)
    sw      t6, 8(s1)
    lw      a7, 8(s1)
    .globl mul_delayed_store_end
mul_delayed_store_end:

    # Wrong path stores must not modify scratch; branch target confirms zero.
    .globl wrong_path_stores_begin
wrong_path_stores_begin:
    beq     x0, x0, branch_target
    sw      t6, 16(s1)
branch_target:
    bne     t5, x0, after_wrong_path
    sb      t5, 16(s1)
after_wrong_path:
    lw      a0, 16(s1)
    .globl wrong_path_stores_end
wrong_path_stores_end:

    # Repeated byte-lane wrap leaves a deterministic final word.
    .globl byte_lane_wrap_begin
byte_lane_wrap_begin:
    addi    t0, x0, 0
    addi    t1, x0, 0x40
wrap_loop:
    andi    t2, t0, 3
    add     t3, s1, t2
    add     t4, t1, t0
    sb      t4, 20(t3)
    addi    t0, t0, 1
    slti    t5, t0, 17
    bne     t5, x0, wrap_loop
    lw      a1, 20(s1)
    .globl byte_lane_wrap_end

    # Commit architectural result registers to a compact signature area.
    sw      t0, 0(gp)
    sw      t3, 4(gp)
    sw      t4, 8(gp)
    sw      s2, 12(gp)
    sw      s3, 16(gp)
    sw      s4, 20(gp)
    sw      s5, 24(gp)
    sw      s6, 28(gp)
    sw      s7, 32(gp)
    sw      s8, 36(gp)
    sw      s9, 40(gp)
    sw      s10, 44(gp)
    sw      s11, 48(gp)
    sw      a4, 52(gp)
    sw      a5, 56(gp)
    sw      t0, 60(gp)
    sw      a6, 64(gp)
    sw      a7, 68(gp)
    sw      a0, 72(gp)
    sw      a1, 76(gp)
    sw      t6, 80(gp)
    sw      t5, 84(gp)
    sw      t4, 88(gp)
    sw      t3, 92(gp)
    sw      t2, 96(gp)
    sw      t1, 100(gp)
    sw      t0, 104(gp)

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
words:
    .word 0x10000000, 0x10000001, 0x10000002, 0x10000003
    .word 0x10000004, 0x10000005, 0x10000006, 0x10000007
    .word 0x10000008, 0x10000009, 0x1000000a, 0x1000000b
    .word 0x1000000c, 0x1000000d, 0x1000000e, 0x1000000f
    .word 0x5a5a5123
pointer0: .word pointer1
pointer1: .word pointer2
pointer2: .word pointer3
pointer3: .word words + 20
scratch_pointer: .word scratch
scratch: .word 0, 0, 0, 0, 0, 0, 0
    .globl begin_signature
    .globl end_signature
begin_signature:
    .rept 38
    .word 0
    .endr
end_signature:
