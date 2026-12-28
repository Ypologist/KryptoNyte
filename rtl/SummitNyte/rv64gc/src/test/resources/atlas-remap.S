# Warm both data access classes. Replace the physical page under the
# same VA and ASID. Then leave read permission intact and revoke write.
.option norelax
.option norvc
.section .text.init,"ax"
.globl _start,tohost,fromhost,fail_store
.macro table_entry table,offset,next,permission
    la t0,\table
    la t1,\next
    srli t1,t1,2
    ori t1,t1,\permission
    sd t1,\offset(t0)
.endm
_start:
    li t0,0x21ffffff
    csrw pmpaddr0,t0
    li t0,0x1f
    csrw pmpcfg0,t0
    la t0,handler
    csrw stvec,t0
    li t0,0x8000
    csrw medeleg,t0
    la t0,root
    li t1,0x200000cf
    sd t1,16(t0)                  # supervisor code/data via identity gigapage
    table_entry root,8,second,1
    table_entry second,0,last,1
    table_entry last,0,old,0xc7
    la t0,root
    srli t0,t0,12
    li t1,0x8000100000000000        # Sv39, ASID 1
    or t0,t0,t1
    csrw satp,t0
    sfence.vma
#ifdef FJORD_TRANSFER
    li t0,0x6800
    csrw mstatus,t0
#else
    li t0,0x800
    csrw mstatus,t0
#endif
    la t0,start_s
    csrw mepc,t0
    mret

start_s:
#ifdef FJORD_TRANSFER
    # An identity-mapped spill lets the integer checker inspect all bits.
    la s4,spill
#endif
    li s0,0x40000000
    li s1,19
    jal warm
    table_entry last,0,newpage,0xc7
    li s2,1
    sfence.vma s0,s2
    li s1,41
    jal warm
    # Read-only leaf, A set and D clear.
    table_entry last,0,newpage,0x43
    sfence.vma s0,zero
    li t3,32
    li t4,0
read_only:
#ifdef FJORD_TRANSFER
    fld f0,0(s0)
    fsd f0,0(s4)
    ld t2,0(s4)
#else
    ld t2,0(s0)
#endif
    add t4,t4,t2
    addi t3,t3,-1
    bnez t3,read_only
    li t0,1312
    bne t4,t0,fail
    la s3,markers
    li t0,57
    sd t0,0(s3)
fail_store:
#ifdef FJORD_TRANSFER
    fsd f0,8(s0)
    fsd f0,8(s3)
#else
    sd zero,8(s0)
    sd t0,8(s3)
#endif
    j fail

warm:
    li t3,64
    li t4,0
again:
#ifdef FJORD_TRANSFER
    fld f0,0(s0)
    fsd f0,0(s4)
    ld t2,0(s4)
#else
    ld t2,0(s0)
#endif
    bne t2,s1,fail
    add t4,t4,t2
    sd t4,8(s0)
    addi t3,t3,-1
    bnez t3,again
    ret

handler:
    csrr t0,scause
    li t1,15
    bne t0,t1,fail
    csrr t0,sepc
    la t1,fail_store
    bne t0,t1,fail
    csrr t0,stval
    addi t1,s0,8
    bne t0,t1,fail
    la t0,old
    ld t1,8(t0)
    li t2,1216
    bne t1,t2,fail
    la t0,newpage
    ld t1,8(t0)
    li t2,2624
    bne t1,t2,fail
    ld t1,0(s3)
    li t2,57
    bne t1,t2,fail
    ld t1,8(s3)
    bnez t1,fail
    la t0,last
    ld t1,0(t0)
    andi t1,t1,0x80
    bnez t1,fail
    li a0,1
    j publish
fail:
    li a0,3
publish:
    la t0,tohost
    sd a0,0(t0)
1:  j 1b
.section .tohost,"aw"
.balign 8
tohost: .dword 0
fromhost: .dword 0
.section .data,"aw"
.balign 4096
root: .zero 4096
second: .zero 4096
last: .zero 4096
old: .dword 19,0
.balign 4096
newpage: .dword 41,0
.balign 4096
markers: .dword 0,0
#ifdef FJORD_TRANSFER
.balign 4096
spill: .dword 0
#endif
