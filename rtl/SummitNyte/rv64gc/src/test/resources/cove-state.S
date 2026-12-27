# The arithmetic operands must survive disabled-state traps. A scalar
# vector key cannot overlap the destination. No FP status is required.
.option norvc
.option norelax
.section .text.init,"ax"
.globl _start,tohost,fromhost
_start:
    la t0,skip
    csrw mtvec,t0
    li t0,0x600
    csrw mstatus,t0
    vsetivli t0,4,e32,m1,tu,mu
    la t2,payload
    vle32.v v1,(t2)
    vxor.vv v2,v1,v1
    li s1,0
    li t0,0x600
    csrc mstatus,t0
    vaesem.vv v1,v2
    vaesdm.vs v1,v2
    csrs mstatus,t0
    # Reserved overlapping groups for the .vs form, SEW=32, LMUL=1.
    .word 0xa61120f7
    li t3,3
    bne s1,t3,fail
    vxor.vv v4,v1,v2
    vaesem.vv v1,v2
    li t0,1
    j publish
.balign 4
skip:
    csrr t1,mcause
    li t3,2
    bne t1,t3,fail
    csrr t1,mepc
    addi t1,t1,4
    csrw mepc,t1
    addi s1,s1,1
    mret
fail:
    li t0,3
publish:
    la t1,tohost
    sd t0,0(t1)
1:  j 1b
.section .tohost,"aw"
.balign 8
tohost: .dword 0
fromhost: .dword 0
.section .data,"aw"
.balign 16
payload: .word 0x01020304,0x12345678,0x87654321,0xfedcba98
