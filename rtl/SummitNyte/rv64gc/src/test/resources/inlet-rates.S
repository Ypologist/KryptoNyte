# Repeat full groups long enough to expose initiation and recurrence.
# All values are exact. A full register comparison is performed by inlet.py.
.option norelax
.option norvc
.section .text.init,"ax"
.globl _start,tohost,fromhost
_start:
    li t0,0x6600
    csrs mstatus,t0
    li t0,1
    fcvt.s.w f0,t0
    fcvt.d.w f1,t0
    la t0,ones
    vsetivli t1,4,e32,m1,tu,mu
    vle32.v v0,(t0)
    vadd.vv v21,v0,v0
    vsub.vv v1,v0,v0
    # Both classes use the same six paths on the same clocks.
mixed:
    .rept 32
    vfadd.vv v4,v0,v0
    fadd.s f4,f0,f0
    vfmul.vv v5,v0,v0
    fmul.d f5,f1,f1
    vfadd.vv v6,v0,v1
    fadd.d f6,f1,f1
    .endr
    # Wrong-path divide-by-zero must leave fflags alone.
    li s1,1
    divu s2,s1,s1
    bnez s2,correct
    vfdiv.vv v0,v0,v1
    fdiv.s f1,f0,f2
correct:
    csrr t1,fflags
    bnez t1,fail
    # A shortened active prefix must mask both flags and updates.
    la t0,inactive
    vle32.v v2,(t0)
    vadd.vv v3,v0,v1
    vsetivli zero,2,e32,m1,tu,mu
    vfdiv.vv v3,v0,v2
    vsetivli zero,0,e32,m1,tu,mu
    vfdiv.vv v3,v0,v1
    csrr t0,fflags
    bnez t0,fail
    .macro sample op,src
    fence.i
    .rept 16
    \op v8,\src
    \op v9,\src
    \op v10,\src
    \op v11,\src
    \op v12,\src
    \op v13,\src
    .endr
    .endm
    .macro group bits
    vsub.vv v1,v0,v0
    sample vfadd.vv,"v0,v1"
    sample vfmul.vv,"v0,v0"
    # vfmacc also reads the old destination. Six accumulators revisit
    # their inputs too soon to test six independent grants at latency 4.
    # Initialize 24 streams explicitly, then keep the six-chain control.
    .irp n,8,9,10,11,12,13,14,15,16,17,18,19,20,21,22,23,24,25,26,27,28,29,30,31
    vxor.vv v\n,v0,v0
    .endr
    fence.i
    .rept 4
    .irp n,8,9,10,11,12,13,14,15,16,17,18,19,20,21,22,23,24,25,26,27,28,29,30,31
    vfmacc.vv v\n,v0,v0
    .endr
    .endr
    sample vfmacc.vv,"v0,v0"
    sample vfdiv.vv,"v0,v0"
    sample vfsqrt.v,v0
    fence.i
    .rept 32
    vfadd.vv v0,v0,v1
    .endr
    fence.i
    .rept 32
    vfmul.vv v0,v0,v0
    .endr
    fence.i
    .rept 32
    vfmacc.vv v0,v1,v1
    .endr
    fence.i
    .rept 32
    vfdiv.vv v0,v0,v0
    .endr
    fence.i
    .rept 32
    vfsqrt.v v0,v0
    .endr
    .endm
    vsetivli zero,4,e32,m1,tu,mu
    group 32
    vsetivli zero,2,e64,m1,tu,mu
    la t0,twins
    vle64.v v0,(t0)
    group 64
    csrr t0,fflags
    bnez t0,fail
    li t0,1
    j send
fail:
    li t0,3
send:
    la t1,tohost
    sd t0,0(t1)
1:  j 1b
.section .tohost,"aw"
.balign 8
tohost: .dword 0
fromhost: .dword 0
.section .data,"aw"
.balign 16
ones: .rept 4
    .word 0x3f800000
    .endr
inactive: .word 0x3f800000,0x40000000,0,0
twins: .dword 0x3ff0000000000000,0x3ff0000000000000
