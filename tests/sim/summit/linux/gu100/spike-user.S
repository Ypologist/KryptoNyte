/* User image reference only. Three ECALLs receive simple successful replies.
 * There is no SBI, Linux, scheduler, page translation or timing model here. */
.option norelax
.section .text.init,"ax"
.globl _start,tohost,fromhost
_start:
    li t0,-1
    csrw pmpaddr0,t0
    li t0,31
    csrw pmpcfg0,t0
    la t0,service
    csrw mtvec,t0
    li t0,0x2800000
    csrw mepc,t0
    li t0,0x6000
    csrw mstatus,t0
    li sp,0x2bffff0
    mret
.balign 4
service:
    csrw mscratch,t0
    csrr t0,mcause
    addi t0,t0,-8
    bnez t0,bad
    addi t0,a7,-122
    beqz t0,pin
    addi t0,a7,-64
    beqz t0,write
    addi t0,a7,-93
    bnez t0,bad
    bnez a0,bad
    li t0,1
    j finish
pin:
    bnez a0,bad
    addi t0,a1,-8
    bnez t0,bad
    ld t0,0(a2)
    addi t0,t0,-1
    bnez t0,bad
    j resume
write:
    addi t0,a0,-1
    bnez t0,bad
    mv a0,a2
resume:
    csrr t0,mepc
    addi t0,t0,4
    csrw mepc,t0
    csrr t0,mscratch
    mret
bad:
    li t0,3
finish:
    la t1,tohost
    sd t0,0(t1)
1:  j 1b
.section .tohost,"aw"
.balign 64
tohost: .dword 0
fromhost: .dword 0
.section .user,"a"
.incbin "user.bin"
