# One dependent chain. Each PC observes one location per eight hops on
# the eight-node ring. Only initialized data differ across the two cases.
.text
.balign 4
.globl main
main:
  la a0, chain
  li a1, 1024
.globl roi_begin
roi_begin:
  mv a2, zero
1:
.rept 8
  ld a0, 0(a0)
  ld a4, 8(a0)
  add a2, a2, a4
.endr
  addi a1, a1, -1
  bnez a1, 1b
.globl roi_end
roi_end:
  la a4, chain
  bne a0, a4, 2f
  la a4, answer
  ld a4, 0(a4)
  sub a0, a2, a4
  ret
2:li a0, 1
  ret
.data
.balign 64
chain:
.include "links.inc"
