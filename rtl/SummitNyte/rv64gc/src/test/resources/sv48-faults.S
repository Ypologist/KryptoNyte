.option norvc
.option norelax
.section .text.init,"ax"
.globl _start, tohost, fromhost
_start:
    # Start with a nonzero root and ASID. An unsupported MODE must leave
    # *all* satp fields alone, even when the proposed PPN also changes.
    la s1,root
    srli s1,s1,12
    li t0,0x8000100000000000
    or s1,s1,t0
    csrw satp,s1
    csrr s1,satp
    beqz s1,fail
#ifdef SV39_ONLY
    li t0,0x9000000000000123
#else
    li t0,0xf000000000000123
#endif
    csrw satp,t0
    csrr t1,satp
    bne t1,s1,fail
#ifdef SV39_ONLY
    j pass
#else
    li t0,0x21ffffff
    csrw pmpaddr0,t0
    li t0,0x1f
    csrw pmpcfg0,t0
    la t0,root
    li t1,0xcf
    sd t1,0(t0)
    # The next root entry is invalid. A write must fault, not dirty it.
    sd zero,8(t0)
    srli t0,t0,12
    li t1,0x9000000000000000
    or t0,t0,t1
    csrw satp,t0
    csrr t1,satp
    bne t1,t0,fail
    sfence.vma
    la t0,instruction_fault
    csrw stvec,t0
    li t0,0x9000
    csrw medeleg,t0
    li t0,0x1800
    csrc mstatus,t0
    li t0,0x800
    csrs mstatus,t0
    la t0,launch
    csrw mepc,t0
    mret

launch:
    li s3,0x0000800000000000  # bit 47 one, upper bits zero
    jalr ra,0(s3)
link:
    j fail

instruction_fault:
    la t0,link
    bne ra,t0,fail
    csrr t0,scause
    li t1,12
    bne t0,t1,fail
    csrr t0,sepc
    bne t0,s3,fail
    csrr t0,stval
    bne t0,s3,fail
    la t0,store_fault
    csrw stvec,t0
    la t0,resume
    csrw sepc,t0
    sret

resume:
    li s3,0x8000000000
    li s4,73
invalid_store:
    sd s4,0(s3)
    j fail

store_fault:
    csrr t0,scause
    li t1,15
    bne t0,t1,fail
    csrr t0,sepc
    la t1,invalid_store
    bne t0,t1,fail
    csrr t0,stval
    bne t0,s3,fail
    la t0,root
    ld t1,8(t0)
    bnez t1,fail
#endif
pass:
    li a0,1
    j finish
fail:
    li a0,3
finish:
    la t0,tohost
    sd a0,0(t0)
1:  j 1b

.section .tohost,"aw"
.balign 8
tohost: .dword 0
fromhost: .dword 0
.section .bss,"aw",@nobits
.balign 4096
root: .space 4096
