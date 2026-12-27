# Observe flags separately, before an operation can hide an earlier
# discrepancy by setting the same sticky bit. The two register namespaces
# use the same indices with different input layouts.
.option norvc
.option norelax
.section .text.init,"ax"
.globl _start,tohost,fromhost
_start:
    li t0,0x6600
    csrs mstatus,t0
    vsetivli t0,8,e16,m1,tu,mu
    .irp rm,0,1,2,3,4
    csrwi frm,\rm
    la t0,samples
    li t1,16
1:
    flh f1,0(t0)
    flh f2,32(t0)
    flh f3,64(t0)
    vle16.v v1,(t0)
    addi t2,t0,32
    vle16.v v2,(t2)
    addi t2,t0,64
    vle16.v v3,(t2)
    csrw fflags,zero
    fadd.h f4,f1,f2
    csrrw s0,fflags,zero
    fsub.h f4,f1,f2
    csrrw s0,fflags,zero
    fmul.h f4,f1,f2
    csrrw s0,fflags,zero
    fdiv.h f4,f1,f2
    csrrw s0,fflags,zero
    fsqrt.h f4,f1
    csrrw s0,fflags,zero
    fmadd.h f4,f1,f2,f3
    csrrw s0,fflags,zero
    fmsub.h f4,f1,f2,f3
    csrrw s0,fflags,zero
    fnmadd.h f4,f1,f2,f3
    csrrw s0,fflags,zero
    fnmsub.h f4,f1,f2,f3
    csrrw s0,fflags,zero
    vfadd.vv v4,v1,v2
    csrrw s0,fflags,zero
    vfsub.vv v4,v1,v2
    csrrw s0,fflags,zero
    vfmul.vv v4,v1,v2
    csrrw s0,fflags,zero
    vfdiv.vv v4,v1,v2
    csrrw s0,fflags,zero
    vfsqrt.v v4,v1
    csrrw s0,fflags,zero
    vfmacc.vv v3,v1,v2
    csrrw s0,fflags,zero
    addi t0,t0,2
    addi t1,t1,-1
    bnez t1,1b
    .endr
    li t0,1
    la t1,tohost
    sd t0,0(t1)
1:  j 1b
.section .tohost,"aw"
.balign 8
tohost: .dword 0
fromhost: .dword 0
.section .data,"aw"
.balign 16
samples:
    # ±0, subnormals, normal boundaries, infinities, quiet and signaling NaNs.
    .half 0x0000,0x8000,0x3c00,0x3c01,0x7bff,0x0001,0x83ff,0x03ff
    .half 0x0400,0x7c00,0xfc00,0x7e33,0x7d01,0xbc00,0x3649,0xfbef
    .half 0x0000,0x7c00,0x4200,0x3bfe,0x4000,0x3800,0x0001,0x4000
    .half 0x3bff,0x7c00,0xbc00,0x0001,0x4200,0x0000,0x4dd5,0x0023
    .half 0x3c00,0x7e33,0x0001,0xbc00,0xfbff,0x8000,0x03ff,0x8400
    .half 0x8400,0xfc00,0x7c00,0x7d01,0x4200,0x7c00,0xf16a,0x3000
    .half 0x0000,0x3c00,0x4000,0x4200,0x4400,0x4500,0x4600,0x4700
