# Linux RV64 static user test. Pin the process before reading the CPU twice.
.section .text
.global _start
_start:
    addi sp, sp, -32
    ld t0, 32(sp)
    li t1, 2
    bne t0, t1, fail
    ld t0, 48(sp)
    lbu s0, 0(t0)
    addi s0, s0, -48
    li t0, 1
    bgtu s0, t0, fail
    sll t0, t0, s0
    sd t0, 0(sp)
    li a0, 0
    li a1, 8
    mv a2, sp
    li a7, 122                # sched_setaffinity
    ecall
    bnez a0, fail
    call verify_cpu
    li t0, 10000
    li s1, 0
    fmv.d.x ft0, zero
1:  add s1, s1, t0
    fcvt.d.l ft1, t0
    fadd.d ft0, ft0, ft1
    addi t0, t0, -1
    bnez t0, 1b
    li t0, 50005000
    bne s1, t0, fail
    fcvt.l.d t1, ft0
    bne t0, t1, fail
    call verify_cpu
    mv a0, zero
    j finish
verify_cpu:
    mv a0, sp
    li a1, 0
    li a2, 0
    li a7, 168                # getcpu
    ecall
    bnez a0, fail
    lw t0, 0(sp)
    bne t0, s0, fail
    ret
fail:
    li a0, 1
finish:
    li a7, 93
    ecall
