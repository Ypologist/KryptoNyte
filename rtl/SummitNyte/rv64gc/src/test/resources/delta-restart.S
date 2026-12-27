# Precise vector restart, non-idempotent first four elements. A PMP
# denial in S-mode affects just bytes 8..15. The M-mode handler changes
# the prefix before allowing a retry. Restarting at 0 would fail.
.option norelax
.option norvc
.section .text.init,"ax"
.globl _start, tohost, fromhost
_start:
    li t0,0x6e00
    csrw mstatus,t0
    la t0,mtrap
    csrw mtvec,t0
    li t0,0x21ffffff
    csrw pmpaddr1,t0
    li s0,0
    la s1,src
    la s2,dst
    addi s3,s1,8
    srli t0,s3,2
    csrw pmpaddr0,t0
    li t0,0x1f18
    csrw pmpcfg0,t0
    la t0,run
    csrw mepc,t0
    mret
run:
    li s7,8
    vsetvli s6,s7,e16,m1,tu,mu
    bne s6,s7,fail
load:
    vle16.v v9,(s1)
    csrr t0,vstart
    bnez t0,fail
    li t1,1
    bne t1,s0,fail
store:
    vse16.v v9,(s2)
    csrr t0,vstart
    bnez t0,fail
    li t1,2
    bne t1,s0,fail
    ld t0,0(s2)
    li t1,0x5555
    bne t0,t1,fail
    ld t0,8(s2)
    ld t1,8(s1)
    bne t0,t1,fail
    # Spike rejects nonzero arithmetic vstart. Prove register data after both memory restarts.
    vadd.vv v9,v9,v9
    csrr t0,vstart
    bnez t0,fail
    vse16.v v9,(s2)
    ld t0,0(s2)
    li t1,0x400000002
    bne t0,t1,fail
    ld t0,8(s2)
    li t1,0x800000006
    bne t0,t1,fail
    li t0,1
    j publish
.balign 4
mtrap:
    csrr t0,vstart
    li t1,4
    bne t0,t1,fail
    csrr t0,mtval
    bne t0,s3,fail
    csrr t0,mcause
    csrr t2,mepc
    bnez s0,second
    li t1,5
    bne t0,t1,fail
    la t1,load
    bne t2,t1,fail
    sd zero,0(s1)
    addi s3,s2,8
    srli t0,s3,2
    csrw pmpaddr0,t0
    li s0,1
    mret
second:
    li t1,7
    bne t0,t1,fail
    la t1,store
    bne t2,t1,fail
    ld t0,0(s2)
    li t1,0x200000001
    bne t0,t1,fail
    ld t0,8(s2)
    bnez t0,fail
    li t0,0x5555
    sd t0,0(s2)
    li t0,0x1f00
    csrw pmpcfg0,t0
    li s0,2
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
src: .word 1,2,3,4
dst: .word 0,0,0,0
