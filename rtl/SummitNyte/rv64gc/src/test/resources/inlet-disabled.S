# Decode guard tests: standard instructions with VS off and FS on, then
# reserved fields. No FP load, FP store or VR side effect is permitted.
.option norelax
.option norvc
.section .text.init,"ax"
.globl _start,tohost,fromhost
_start:
    li t0,0x6000
    csrw mstatus,t0
    la t0,skip
    csrw mtvec,t0
    li s1,0
    li t1,0x55
    fmv.d.x f5,t1
    la s0,data
    vle32.v v5,(s0)
    vse64.v v5,(s0)
    vadd.vv v5,v5,v5
    fmv.x.d t2,f5
    bne t1,t2,fail
    li t0,0x600
    csrs mstatus,t0
    vsetivli zero,4,e32,m1,tu,mu
    vle32.v v5,(s0)
    # Reserved OP-V function for this arithmetic class must trap.
    .word 0xfef792d7
    vfadd.vv v6,v5,v5
    ld t2,0(s0)
    li t0,0x400000003f800000
    bne t0,t2,fail
    li t0,4
    bne s1,t0,fail
    li t0,1
    j done
.balign 4
skip:
    csrr t0,mcause
    li t2,2
    bne t0,t2,fail
    addi s1,s1,1
    csrr t0,mepc
    addi t0,t0,4
    csrw mepc,t0
    mret
fail:
    li t0,3
done:
    la t1,tohost
    sd t0,0(t1)
1:  j 1b
.section .tohost,"aw"
.balign 8
tohost: .dword 0
fromhost: .dword 0
.section .data,"aw"
.balign 16
data: .word 0x3f800000,0x40000000,0,0
