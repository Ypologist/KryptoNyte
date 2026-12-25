    # Spike initializes floating registers to all ones. DeepNyte resets them
    # to zero. Match this unspecified power-up state before the measured image,
    # including values that the ABI saves before writing a callee-saved FPR.
    .section .text
    .global _start
_start:
    lui t0,2
    csrs mstatus,t0
    .irp n,0,1,2,3,4,5,6,7,8,9,10,11,12,13,14,15,16,17,18,19,20,21,22,23,24,25,26,27,28,29,30,31
    fcvt.d.w f\n,zero
    .endr
    csrw fcsr,zero
    csrw mstatus,zero
    li t0,0
    j image
    .section .data
image:
    .incbin "code.bin"
