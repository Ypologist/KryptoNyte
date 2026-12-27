.option norvc
.option norelax
.section .text.init,"ax"
.globl _start, tohost, fromhost
_start:
    # Give S-mode and its implicit page-table reads access to this RAM.
    li t0,0x21ffffff
    csrw pmpaddr0,t0
    li t0,0x1f
    csrw pmpcfg0,t0
    sfence.vma zero,zero
    la t0, s_trap
    csrw stvec, t0

    # Sv48 root: a level-3 identity leaf covers the ROM and data at 0x80000000.
    la t0, root48
    li t1, 0xcf                 # V|R|W|X|A|D, 512 GiB leaf at PA 0
    sd t1, 0(t0)
    la t0, root39
    li t1, 0x200000cf           # Sv39 1 GiB identity leaf at PA 0x80000000
    sd t1, 16(t0)               # root39[2]
    la t0, root48

    # VA 0x0000100000000000: VPN3=32, lower VPN fields=0.
    la t1, l2_a
    srli t1, t1, 12
    slli t1, t1, 10
    ori t1, t1, 1
    sd t1, 256(t0)              # root[32]
    la t1, l1_a
    srli t1, t1, 12
    slli t1, t1, 10
    ori t1, t1, 1
    la t2, l2_a
    sd t1, 0(t2)
    la t1, l0_a
    srli t1, t1, 12
    slli t1, t1, 10
    ori t1, t1, 1
    la t2, l1_a
    sd t1, 0(t2)

    # VA 0x0000200000000000: VPN3=64, same low 27 VPN bits.
    la t1, l2_b
    srli t1, t1, 12
    slli t1, t1, 10
    ori t1, t1, 1
    sd t1, 512(t0)              # root[64]
    la t1, l1_b
    srli t1, t1, 12
    slli t1, t1, 10
    ori t1, t1, 1
    la t2, l2_b
    sd t1, 0(t2)
    la t1, l0_b
    srli t1, t1, 12
    slli t1, t1, 10
    ori t1, t1, 1
    la t2, l1_b
    sd t1, 0(t2)

    # Level-zero PTEs for the two high VPN3 addresses.
    la t1, phys_a
    srli t1, t1, 12
    slli t1, t1, 10
    ori t1, t1, 0xc7             # V|R|W|A|D
    la t2, l0_a
    sd t1, 0(t2)
    la t1, phys_b
    srli t1, t1, 12
    slli t1, t1, 10
    ori t1, t1, 0xc7
    la t2, l0_b
    sd t1, 0(t2)

    # The following 4 KiB page in the second region belongs to U.
    la t1, user_code
    srli t1, t1, 12
    slli t1, t1, 10
    ori t1, t1, 0x5b            # V|R|X|U|A
    sd t1, 8(t2)

    sfence.vma zero, zero
    li t0, (1 << 13)
    csrs medeleg, t0            # delegate the expected S-mode page fault
    la t0, root48
    srli t0, t0, 12
    li t1, 9
    slli t1, t1, 60
    or t0, t0, t1
    csrw satp, t0               # MODE=9, Sv48
    csrr t1,satp
    bne t0,t1,fail
    sfence.vma zero, zero

    li t0, 0x1800               # clear MPP, then enter S mode
    csrc mstatus, t0
    li t0, 0x800
    csrs mstatus, t0
    la t0, s_start
    csrw mepc, t0
    mret

s_start:
    li s0, 0x0000100000000000
    ld t0, 0(s0)
    li t1, 0x13579bdf
    bne t0, t1, fail

    li s0, 0x0000200000000000
    ld t0, 0(s0)
    li t1, 0x2468ace0
    bne t0, t1, fail

    # Remap the first high VA to a third physical page and invalidate its TLB entry.
    la t0, l0_a
    la t1, phys_c
    srli t1, t1, 12
    slli t1, t1, 10
    ori t1, t1, 0xc7
    sd t1, 0(t0)
    li t2, 0x0000100000000000
    sfence.vma t2, zero
    li s0, 0x0000100000000000
    ld t0, 0(s0)
    li t1, 0x55aa33cc
    bne t0, t1, fail

    # A noncanonical Sv48 address must trap before completing the load.
    li t0,743
    li s0, 0x0001000000000000
noncanonical_load:
    ld t0, 0(s0)
    j fail

after_fault:
    la t0, user_trap
    csrw stvec, t0
    li s1, 0x0000100000000000
    li s2, 0x0000200000001000
    csrw sepc, s2
    li t0, 256
    csrc sstatus, t0
    li s5,743
    sret

user_trap:
    csrr t0, scause
    li t1,13
    bne t0,t1,fail
    csrr t0, sepc
    addi t1,s2,8
    bne t0,t1,fail
    csrr t0,stval
    bne t0,s1,fail
    bne s7,s2,fail
    li t1,0x24681357
    bne t1,s6,fail
    li t1,743
    bne t1,s5,fail
    csrr t0,sstatus
    andi t0,t0,256
    bnez t0,fail
    li t0,256
    csrs sstatus,t0
    la t0,after_user
    csrw sepc,t0
    sret

after_user:
    # Switch the live S-mode context to Sv39 and confirm ordinary code/data access.
    la t0, root39
    srli t0, t0, 12
    li t1, 8
    slli t1, t1, 60
    or t0, t0, t1
    csrw satp, t0
    csrr t1,satp
    bne t0,t1,fail
    sfence.vma zero, zero
    la t0, phys_a
    ld t0, 0(t0)
    li t1, 0x13579bdf
    bne t0, t1, fail
    li a0, 1
    j finish

s_trap:
    li t1,743
    bne t0,t1,fail
    csrr t0,stval
    bne t0,s0,fail
    csrr t0, scause
    li t1, 13                  # load page fault
    bne t0, t1, fail
    csrr t0, sepc
    la t1, noncanonical_load
    bne t0, t1, fail
    la t0, after_fault
    csrw sepc, t0
    sret

fail:
    li a0, 3
finish:
    la t0, tohost
    sd a0, 0(t0)
1:  j 1b

.balign 4096
user_code:
    auipc s7,0
    ld s6,16(s7)
    ld s5,0(s1)                 # supervisor-only page
    j .
    .dword 0x24681357

.section .tohost,"aw"
.balign 8
tohost: .dword 0
fromhost: .dword 0

.section .data,"aw"
.balign 4096
phys_a: .dword 0x13579bdf
.balign 4096
phys_b: .dword 0x2468ace0
.balign 4096
phys_c: .dword 0x55aa33cc

.section .bss,"aw",@nobits
.balign 4096
root48: .space 4096
.balign 4096
l2_a: .space 4096
.balign 4096
l1_a: .space 4096
.balign 4096
l0_a: .space 4096
.balign 4096
l2_b: .space 4096
.balign 4096
l1_b: .space 4096
.balign 4096
l0_b: .space 4096
.balign 4096
root39: .space 4096
