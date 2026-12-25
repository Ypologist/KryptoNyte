.section .text.init,"ax",@progbits
.globl _start
_start:
  la gp, __global_pointer$
  li sp, 0x90000000
  li t0, 0x6000
  csrs mstatus, t0
  la t0, __bss_start
  la t1, __bss_end
1: bgeu t0, t1, 2f
  sd zero, 0(t0)
  addi t0, t0, 8
  j 1b
2: call main
  snez a0, a0
  slli a0, a0, 1
  addi a0, a0, 1
  la t0, tohost
  sd a0, 0(t0)
3: j 3b
.globl _exit
_exit:
  la t0, tohost
  li t1, 3
  sd t1, 0(t0)
4: j 4b

.section .tohost,"aw",@progbits
.align 3
.globl tohost
.globl fromhost
tohost: .dword 0
fromhost: .dword 0
