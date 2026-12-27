# Scalar and packed binary16. Separate initiation from dependent chains.
.option norvc
.option norelax
.section .text.init,"ax"
.globl _start,tohost,fromhost
_start:
    li t0,0x6000
    csrs mstatus,t0
    la t0,ones
    flh f0,0(t0)
    # Scalar half is legal while VS is off and vtype is illegal.
    fmul.h f1,f0,f0
    fdiv.h f2,f1,f0
    fsqrt.h f3,f2
    li t1,0x600
    csrs mstatus,t1
    vsetivli t1,8,e16,m1,tu,mu
    li t2,8
    bne t1,t2,fail
    vle16.v v0,(t0)
    vxor.vv v1,v0,v0
    # Mixed scalar/vector short arithmetic and long port contention.
    .rept 16
    fadd.h f4,f0,f0
    vfadd.vv v4,v0,v0
    fmul.h f5,f0,f0
    vfmul.vv v5,v0,v0
    fmul.h f6,f0,f0
    vfmul.vv v6,v0,v0
    .endr
    .rept 8
    vfdiv.vv v4,v0,v0
    fdiv.h f4,f0,f0
    fsqrt.h f5,f0
    vfsqrt.v v5,v0
    .endr
    # Delayed branch. No exception from discarded lanes may reach fflags.
    la t1,zeros
    flh f7,0(t1)
    li t1,1
    divu t2,t1,t1
    bnez t2,safe
    vfdiv.vv v0,v0,v1
    fdiv.h f3,f0,f7
safe:
    frflags t1
    bnez t1,fail
    .macro sample prefix, op, args
    fence.i
measure_\@:
    .rept 4
    .irp n,8,9,10,11,12,13,14,15,16,17,18,19,20,21,22,23,24,25,26,27,28,29,30,31
    \op \prefix\()\n, \args
    .endr
    .endr
    .endm
    .macro chain op, args
    fence.i
measure_\@:
    .rept 32
    \op \args
    .endr
    .endm
    sample f, fadd.h,"f0,f0"
    sample f, fmul.h,"f0,f0"
    sample f, fmadd.h,"f0,f0,f0"
    sample f, fdiv.h,"f0,f0"
    sample f, fsqrt.h,"f0"
    fmul.h f8,f0,f0
    chain fadd.h,"f8,f0,f8"
    chain fmul.h,"f8,f0,f8"
    chain fmadd.h,"f8,f0,f0,f8"
    chain fdiv.h,"f8,f8,f0"
    fmul.h f8,f0,f0
    chain fsqrt.h,"f8,f8"
    sample v, vfadd.vv,"v0,v0"
    sample v, vfmul.vv,"v0,v0"
    sample v, vfmacc.vv,"v0,v0"
    sample v, vfdiv.vv,"v0,v0"
    sample v, vfsqrt.v,"v0"
    vfmul.vv v8,v0,v0
    chain vfadd.vv,"v8,v0,v8"
    chain vfmul.vv,"v8,v0,v8"
    chain vfmacc.vv,"v8,v0,v0"
    chain vfdiv.vv,"v8,v8,v0"
    vfmul.vv v8,v0,v0
    chain vfsqrt.v,"v8,v8"
    frflags t1
    bnez t1,fail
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
ones: .rept 8
    .half 0x3c00
    .endr
zeros: .dword 0
