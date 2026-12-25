.option norvc
.section .text.init
.globl _start
_start:
  la sp, stack_top
  # AMOADD.W must return the sign-extended old word.
  la t0, amo_word
  li t1, 0x80000001
  sw t1, 0(t0)
  li t1, 1
  amoadd.w t2, t1, (t0)
  li t3, -2147483647
  bne t2, t3, fail_amo
  lwu t3, 0(t0)
  li t4, 0x80000
  slli t4, t4, 12
  ori t4, t4, 2
  bne t3, t4, fail_word

  # Root index 2 maps the executing 0x80000000 region with a 2 MiB leaf.
  la t0, root
  la t1, code_l1
  srli t1, t1, 12
  slli t1, t1, 10
  ori t1, t1, 0x21          # V | G: inherited global mapping
  li t2, 2
  slli t2, t2, 3
  add t2, t0, t2
  sd t1, 0(t2)
  la t0, code_l1
  li t1, 0x200000cf         # PPN 0x80000, V/R/W/X/A/D, 2 MiB superpage
  sd t1, 0(t0)             # L1 index 0, VA 0x80000000

  # Target VA 0x40000000: root[1] (G nonleaf) -> L1 -> L0 -> data page.
  la t0, root
  la t1, target_l1
  srli t1, t1, 12
  slli t1, t1, 10
  ori t1, t1, 0x21
  sd t1, 8(t0)
  la t0, target_l1
  la t1, target_l0
  srli t1, t1, 12
  slli t1, t1, 10
  ori t1, t1, 0x21
  sd t1, 0(t0)
  la t0, target_l0
  la t1, target_page
  srli t1, t1, 12
  slli t1, t1, 10
  ori t1, t1, 0x07         # V/R/W. A and D must be updated.
  sd t1, 0(t0)

  la t0, s_trap
  csrw stvec, t0
  li t0, 0x8000
  csrs medeleg, t0
  # Spike can select hardware A/D updates through Svadu. The teaching
  # hart has fixed hardware updates, WARL writes to menvcfg are ignored.
  li t0, 1
  slli t0, t0, 61
  csrs menvcfg, t0
  sfence.vma x0, x0
  la t0, root
  srli t0, t0, 12
  li t1, 8                  # Sv39
  slli t1, t1, 60
  or t0, t0, t1
  csrw satp, t0
  sfence.vma x0, x0
  # S mode, interrupts off, return to supervisor test.
  li t0, 0x1800
  csrc mstatus, t0
  li t0, (1 << 11)
  csrs mstatus, t0          # MPP=S
  la t0, supervisor_test
  csrw mepc, t0
  mret

supervisor_test:
  li t0, 0x111
  li t1, 0x40000000
  sd t0, 0(t1)              # older store must retire
  li t0, 0x222
  li t1, 0x50000000
faulting_store:
  sd t0, 0(t1)              # unmapped: exact store page fault
  li t0, 0x333
  li t1, 0x40000008
  sd t0, 0(t1)              # younger store must not execute
  j fail

s_trap:
  csrr t0, scause
  li t1, 15
  bne t0, t1, fail
  csrr t0, sepc
  la t1, faulting_store
  bne t0, t1, fail
  csrr t0, stval
  li t1, 0x50000000
  bne t0, t1, fail
  la t0, target_page
  ld t1, 0(t0)
  li t2, 0x111
  bne t1, t2, fail
  ld t1, 8(t0)
  bnez t1, fail
  # Confirm G on nonleaf and A/D on leaf PTE, then exercise sfence and sret.
  la t0, root
  ld t1, 8(t0)
  andi t1, t1, 0x20
  beqz t1, fail
  la t0, target_l0
  ld t1, 0(t0)
  andi t1, t1, 0xc0
  li t2, 0xc0
  bne t1, t2, fail
  sfence.vma x0, x0
  la t0, success
  csrw sepc, t0
  sret
success:
  li t0, 1
  la t1, tohost
  sd t0, 0(t1)
1: j 1b

fail_amo:
  li t0, 11
  j write_fail
fail_word:
  li t0, 12
  j write_fail
fail:
  li t0, 3
write_fail:
  la t1, tohost
  sd t0, 0(t1)
1: j 1b

.section .data
.align 3
amo_word: .dword 0
.section .tohost,"aw"
.align 3
.globl tohost
tohost: .dword 0
.globl fromhost
fromhost: .dword 0
.section .bss
.align 12
root: .skip 4096
.align 12
target_l1: .skip 4096
.align 12
target_l0: .skip 4096
.align 12
code_l1: .skip 4096
.align 12
target_page: .skip 4096
.align 16
stack: .skip 4096
stack_top:
