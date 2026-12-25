    # Startup for a zero-filled, 4 MiB RV32I scratchpad. No system services.
    .section .text.init,"ax",@progbits
    .globl _start
_start:
    lui sp, 0x80400
    lui tp, 0x80200
    li a0, 0
    li a1, 0
    call main
    # Embench main returns zero only when the workload's check succeeds.
    snez a0, a0
    slli a0, a0, 1
    addi a0, a0, 1
    lui t0, 0x80040
    sw a0, 0(t0)
1:  j 1b

    # A library abort must never masquerade as a successful verification.
    .globl _exit
_exit:
    li a0, 3
    lui t0, 0x80040
    sw a0, 0(t0)
2:  j 2b
