# An eight-byte inaccessible hole in the middle of an otherwise usable
# 4 KiB page. Testing only the two page endpoints would miss the hole.
.option norelax
.option norvc
.section .text.init,"ax"
.globl _start,tohost,fromhost,denied
_start:
    la t0,scratch
    addi t0,t0,512
    srli t0,t0,2
    csrw pmpaddr0,t0
#ifdef ATLAS_TOR
    # A TOR entry for [scratch+512, scratch+520), with an OFF lower bound.
    addi t0,t0,2
    csrw pmpaddr1,t0
    li t0,0x21ffffff
    csrw pmpaddr2,t0
#ifdef ATLAS_REVOKE
    la t0,revoke
    csrw mtvec,t0
    li t0,0x1f0000                 # start with the ordinary RAM grant
#else
    li t0,0x1f0800
#endif
#else
    # Entry zero is an eight-byte NAPOT region, denying reads and writes.
    li t0,0x21ffffff
    csrw pmpaddr1,t0
    li t0,0x1f18
#endif
    csrw pmpcfg0,t0
    la t0,handler
    csrw stvec,t0
    li t0,32
    csrw medeleg,t0
    la t0,table
    li t1,0x200000cf
    sd t1,16(t0)
    srli t0,t0,12
    li t1,8
    slli t1,t1,60
    or t0,t0,t1
    csrw satp,t0
    sfence.vma
    li t0,0x800
    csrw mstatus,t0
    la t0,start_s
    csrw mepc,t0
    mret
start_s:
    la s0,scratch
    li s1,64
    li s2,0
    li s3,0
again:
    ld t0,0(s0)
    add s2,s2,t0
    addi s3,s3,3
    addi s1,s1,-1
    bnez s1,again
    sd s2,8(s0)
#ifdef ATLAS_REVOKE
    # The very same address must stop working after the change.
    ld t2,512(s0)
    bnez t2,fail
    ecall
#endif
    li t2,0x765
denied:
    ld t2,512(s0)
    sd zero,8(s0)
    j fail
#ifdef ATLAS_REVOKE
revoke:
    csrr t0,mcause
    li t1,9
    bne t0,t1,fail
    li t0,0x1f0800
    csrw pmpcfg0,t0
    sfence.vma
    csrr t0,mepc
    addi t0,t0,4
    csrw mepc,t0
    mret
#endif
handler:
    csrr t0,scause
    li t1,5
    bne t0,t1,fail
    csrr t0,sepc
    la t1,denied
    bne t0,t1,fail
    csrr t0,stval
    addi t1,s0,512
    bne t0,t1,fail
    li t0,0x765
    bne t2,t0,fail
    ld t0,8(s0)
    li t1,448
    bne t0,t1,fail
    li t1,192
    bne s3,t1,fail
    li a0,1
    j exit
fail:
    li a0,3
exit:
    la t0,tohost
    sd a0,0(t0)
1:  j 1b
.section .tohost,"aw"
.balign 8
tohost: .dword 0
fromhost: .dword 0
.section .data,"aw"
.balign 4096
table: .zero 4096
scratch: .dword 7
.zero 4088
