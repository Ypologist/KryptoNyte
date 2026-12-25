// Advisory packet addresses may be stale after FENCE.I. Only the decoded
// instruction can determine which bytes enter the predicted path.
.option norvc
.option norelax
.section .text.init,"ax"
.globl _start,tohost,fromhost,site,old_path,new_path,poison
_start:
    la s0, site
    li s1, 1
    li s2, 8
loop:
    jal ra, site
    bne a0, s1, fail
    addi s2, s2, -1
    bnez s2, loop
    li t0, 2
    beq s1, t0, done
    // Rewrite the first transfer, retaining its PC and BHT/packet index.
    li t1, 0x0c00006f
    sw t1, 0(s0)
    li s1, 2
    li s2, 8
    fence.i
    j loop
done:
    la t0, guard
    ld t1, 0(t0)
    bnez t1, fail
    li t0, 1
    j finish
fail:
    li t0, 3
finish:
    la t1, tohost
    sd t0, 0(t1)
1:  j 1b

.balign 128
site:
    j old_path
    j poison
.org site+64
old_path:
    li a0, 1
    bne a0, s1, poison
    jr ra
.org site+192
new_path:
    li a0, 2
    jr ra
poison:
    la t0, guard
    sd s1, 0(t0)
    j fail
.section .tohost,"aw"
.balign 8
tohost: .dword 0
fromhost: .dword 0
guard: .dword 0
