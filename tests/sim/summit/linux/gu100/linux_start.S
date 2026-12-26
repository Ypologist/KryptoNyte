    .section .text.start,"ax",@progbits
    .globl _start
    .type _start,@function
_start:
    /* Pin this process before any timed CoreMark work. */
    call linux_pin_cpu0
    bnez a0, 1f
    call main
    call summit_crc_check
    bnez a0, 2f
    la a1, pass_msg
    la a2, pass_end
    sub a2, a2, a1
    li a0, 1
    li a7, 64
    ecall
    j 3f
1:
    la a1, affinity_msg
    la a2, affinity_end
    sub a2, a2, a1
    j 4f
2:
    la a1, fail_msg
    la a2, fail_end
    sub a2, a2, a1
4:
    li a0, 1
    li a7, 64                 /* write(1, buffer, length) */
    ecall
    li a0, 1
    j 5f
3:
    li a0, 0
5:
    li a7, 93                 /* exit(status) */
    ecall
6:  j 6b
    .size _start, .-_start
    .section .rodata
pass_msg: .ascii "COREMARK_PASS\n"
pass_end:
fail_msg: .ascii "COREMARK_FAIL\n"
fail_end:
affinity_msg: .ascii "COREMARK_AFFINITY_FAIL\n"
affinity_end:
