# Scalar floating-point data uses the same precise boundary as integer memory.
# At each exception preserve the older store and skip the younger store.
.option norelax
.option norvc
.section .text.init,"ax"
.globl _start,tohost,fromhost,disabled_load,disabled_store,bad_load,bad_store
_start:
    la s0,words
    la t0,handler
    csrw mtvec,t0
    li t0,0x6000
    csrc mstatus,t0
    li s1,0
    li s4,2
    la s2,disabled_load
    la s3,resume_a
disabled_load:
    fld f0,0(s0)
    sd zero,8(s0)
    j fail
resume_a:
    la s2,disabled_store
    la s3,resume_b
disabled_store:
    fsd f0,8(s0)
    sd zero,8(s0)
    j fail
resume_b:
    ld t0,8(s0)
    li t1,3
    bne t0,t1,fail
    li t0,0x6000
    csrs mstatus,t0
    csrwi fflags,8
    li s4,4
    la s2,bad_load
    la s3,resume_c
    addi s5,s0,1
    fld f0,0(s0)
    fsd f0,16(s0)
bad_load:
    fld f0,1(s0)
    fsd f0,24(s0)
    j fail
resume_c:
    li s4,6
    la s2,bad_store
    la s3,resume_d
    addi s5,s0,2
    fsd f0,32(s0)
bad_store:
    fsw f0,2(s0)
    fsd f0,24(s0)
    j fail
resume_d:
    li t0,4
    bne s1,t0,fail
    frflags t0
    li t1,8
    bne t0,t1,fail
    ld t0,0(s0)
    li t1,0x3ff0000000000000
    bne t0,t1,fail
    fmv.x.d t2,f0
    bne t0,t2,fail
    ld t1,16(s0)
    bne t0,t1,fail
    ld t1,32(s0)
    bne t0,t1,fail
    ld t1,24(s0)
    bnez t1,fail
    # The host word is inside the RAM range. It must still go to the
    # precise device path and must be made visible exactly once.
    li t0,1
    fmv.d.x f1,t0
    la t0,tohost
    fsd f1,0(t0)
1:  j 1b
handler:
    csrr t0,mcause
    bne t0,s4,fail
    csrr t0,mepc
    bne t0,s2,fail
    li t0,2
    beq s4,t0,2f
    csrr t0,mtval
    bne t0,s5,fail
    ld t0,16(s0)
    ld t1,0(s0)
    bne t0,t1,fail
    ld t0,24(s0)
    bnez t0,fail
2:  addi s1,s1,1
    csrw mepc,s3
    mret
fail:
    la t0,tohost
    li t1,3
    sd t1,0(t0)
3:  j 3b
.section .tohost,"aw"
.balign 8
tohost: .dword 0
fromhost: .dword 0
.section .data,"aw"
.balign 64
words: .dword 0x3ff0000000000000,3,0,0,0
