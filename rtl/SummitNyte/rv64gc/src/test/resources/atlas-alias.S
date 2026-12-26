.option norvc
.option norelax
.section .text.init,"ax"
.globl _start, tohost, fromhost
_start:
    # Machine bootstrap: allow S-mode page-table traffic and install the S trap.
    li t0,0x21ffffff
    csrw pmpaddr0,t0
    li t0,0x1f
    csrw pmpcfg0,t0
    la t0,s_trap
    csrw stvec,t0

    # Sv48 root identity maps low physical RAM with a level-three leaf.
    la t0,root48
    li t1,0xcf
    sd t1,0(t0)

    # Three distinct VPN3 regions: data alias A, data alias B, and U code.
    la t1,l2_a
    srli t1,t1,12
    slli t1,t1,10
    ori t1,t1,1
    sd t1,256(t0)                  # root[32]
    la t1,l2_b
    srli t1,t1,12
    slli t1,t1,10
    ori t1,t1,1
    sd t1,512(t0)                  # root[64]
    la t1,l2_code
    srli t1,t1,12
    slli t1,t1,10
    ori t1,t1,1
    sd t1,768(t0)                  # root[96]

    # Finish each four-level path; all VPN2 and VPN1 fields are zero.
    la t1,l1_a
    srli t1,t1,12
    slli t1,t1,10
    ori t1,t1,1
    la t2,l2_a
    sd t1,0(t2)
    la t1,l0_a
    srli t1,t1,12
    slli t1,t1,10
    ori t1,t1,1
    la t2,l1_a
    sd t1,0(t2)

    la t1,l1_b
    srli t1,t1,12
    slli t1,t1,10
    ori t1,t1,1
    la t2,l2_b
    sd t1,0(t2)
    la t1,l0_b
    srli t1,t1,12
    slli t1,t1,10
    ori t1,t1,1
    la t2,l1_b
    sd t1,0(t2)

    la t1,l1_code
    srli t1,t1,12
    slli t1,t1,10
    ori t1,t1,1
    la t2,l2_code
    sd t1,0(t2)
    la t1,l0_code
    srli t1,t1,12
    slli t1,t1,10
    ori t1,t1,1
    la t2,l1_code
    sd t1,0(t2)

    # Both writable user aliases target one physical page. A second PTE in
    # alias A maps that same page read-only, so a prior load succeeds there.
    la t1,data_page
    srli t1,t1,12
    slli t1,t1,10
    ori t1,t1,0xd7                 # V|R|W|U|A|D
    la t2,l0_a
    sd t1,0(t2)
    andi t1,t1,-5                  # clear W
    andi t1,t1,-129                # clear D; retain V|R|U|A
    sd t1,8(t2)                    # alias A + 4 KiB: V|R|U|A
    la t2,l0_b
    la t1,data_page
    srli t1,t1,12
    slli t1,t1,10
    ori t1,t1,0xd7
    sd t1,16(t2)                  # VPN0=2: alias B is +0x2000
    la t2,l0_code
    la t1,user_code
    srli t1,t1,12
    slli t1,t1,10
    ori t1,t1,0x5b                 # V|R|X|U|A
    sd t1,0(t2)

    sfence.vma zero,zero
    li t0,(1 << 15)
    csrs medeleg,t0                # S-mode handles expected store page fault
    la t0,root48
    srli t0,t0,12
    li t1,9
    slli t1,t1,60
    or t0,t0,t1
    csrw satp,t0
    csrr t1,satp
    bne t0,t1,fail
    sfence.vma zero,zero

    # Enter S-mode at low identity-mapped code; S configures U context.
    li t0,0x1800
    csrc mstatus,t0
    li t0,0x800
    csrs mstatus,t0
    la t0,s_start
    csrw mepc,t0
    mret

s_start:
    la t0,user_trap
    csrw stvec,t0
    li t0,0x40000                  # SUM permits S handler to inspect U data
    csrs sstatus,t0
    li s1,0x0000100000000000       # writable alias A
    li s2,0x0000200000002000       # writable alias B, same physical page
    li s3,0x0000100000001000       # read-only alias A page
    li t0,0x0000300000000000       # U code mapping
    csrw sepc,t0
    li t0,256                      # clear SPP: sret enters U
    csrc sstatus,t0
    sret

user_trap:
    # Precise fault contract: the store faults, its older store is visible,
    # and the following increment has been squashed.
    csrr t0,scause
    li t1,15
    bne t0,t1,fail
    csrr t0,sepc
    la t1,user_fault_store
    la t2,user_code
    sub t1,t1,t2
    li t2,0x0000300000000000
    add t1,t1,t2                   # compare the U virtual fault PC
    bne t0,t1,fail
    csrr t0,stval
    li t1,0x0000100000001018
    bne t0,t1,fail
    li t1,0x6a31c0de
    bne s7,t1,fail
    ld t0,16(s2)
    li t1,0x13572468
    bne t0,t1,fail
    li a0,1
    j finish

s_trap:
    j fail

fail:
    li a0,3
finish:
    la t0,tohost
    sd a0,0(t0)
1:  j 1b

.balign 4096
user_code:
    # 256 translated iterations. Independent integer chains keep the window
    # busy while alternating stores and loads across the two virtual aliases.
    li t0,0                         # checksum: sum(i) + sum(2*i)
    li t1,0
    li t2,0
    li t3,0
    li t4,0
    li t5,256
    li s4,0x0000200000002000
    li s6,0x0000100000000000
loop:
    addi t1,t1,1
    addi t2,t2,2
    addi t3,t3,3
    addi t4,t4,5
    sd t1,0(s6)
    ld a1,0(s4)                     # load must see preceding alias store
    sd t2,8(s4)
    ld a2,8(s6)                     # and vice versa
    ld a3,32(s6)                   # an unrelated cache read, never forwarded
    add t0,t0,a1
    add t0,t0,a2
    addi t3,t3,7
    addi t4,t4,11
    addi t5,t5,-1
    bnez t5,loop

    li t1,0x345
    bne a3,t1,fail_u
    li t1,98688                    # 3 * 256 * 257 / 2
    bne t0,t1,fail_u
    ld t1,0(s4)
    li t2,256
    bne t1,t2,fail_u
    ld t1,8(s6)
    li t2,512
    bne t1,t2,fail_u

    # Prove the read-only U mapping is readable before provoking its write fault.
    ld t1,0(s3)
    li t2,256
    bne t1,t2,fail_u
    li s7,0x6a31c0de
    li t1,0x13572468
    sd t1,16(s6)                    # older store must remain architecturally visible
user_fault_store:
    sd t2,24(s3)                    # precise store page fault (scause=15)
    addi s7,s7,1                    # must be squashed
    j fail_u
fail_u:
    li a0,3
    la t0,tohost
    sd a0,0(t0)
2:  j 2b

.section .tohost,"aw"
.balign 8
tohost: .dword 0
fromhost: .dword 0

.section .data,"aw"
.balign 4096
data_page: .dword 0,0,0,0,0x345
.zero 4056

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
l2_code: .space 4096
.balign 4096
l1_code: .space 4096
.balign 4096
l0_code: .space 4096
