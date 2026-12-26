#!/usr/bin/env python3
"""Check speculation, retirement and side effects under all four Relay policies."""
from argparse import ArgumentParser
from pathlib import Path
import os
import re
import subprocess as sp

from regression import FIX, compare, run

PROGRAMS = {
"changing_load": r'''
.option norvc
.option norelax
.section .text.init,"ax"
.globl _start,tohost,fromhost
_start:
    la s0, values
    li s1, 0
    li s2, 0
    li s3, 48
load_loop:
    ld t0, 0(s0)             # one static load PC; value changes every trip
    add s1, s1, t0
    addi s0, s0, 8           # address generation is immediately before load
    addi s2, s2, 1
    bltu s2, s3, load_loop
    li t0, 1176              # sum 1..48
    bne s1, t0, fail
    j pass
fail:
    li t0, 3
    j publish
pass:
    li t0, 1
publish:
    la t1, tohost
    sd t0, 0(t1)
1:  j 1b
.section .tohost,"aw"
.balign 8
tohost: .dword 0
fromhost: .dword 0
.section .data,"aw"
.balign 8
values:
    .dword 1,2,3,4,5,6,7,8,9,10,11,12
    .dword 13,14,15,16,17,18,19,20,21,22,23,24
    .dword 25,26,27,28,29,30,31,32,33,34,35,36
    .dword 37,38,39,40,41,42,43,44,45,46,47,48
''',
"late_store_alias": r'''
.option norvc
.option norelax
.section .text.init,"ax"
.globl _start,tohost,fromhost
_start:
    la s0, scratch
    li s1, 0                  # expected sum
    li s2, 0                  # iteration
    li s3, 48
    li s4, 0x13579
store_loop:
    # Data is ready early. The store address depends on DIVU, making its
    # address late/unknown while the younger same-PC load can execute.
    li t0, 0x1000
    add t0, t0, s2
    li t1, 8
    divu t2, t0, t1
    slli t2, t2, 3
    add t2, t2, s0
    sd s4, 0(t2)
    ld t3, 0(s0)              # fixed load PC, trained on non-alias stores
    add s1, s1, t3
    addi s2, s2, 1
    bltu s2, s3, store_loop
    # 48 stores targeted scratch+0x1000.., so the load stayed zero.
    bnez s1, fail

    # Change the next store/load pair to an exact alias. The delayed address
    # now resolves to scratch and the load must observe the store's data.
    li s2, 1
    li s3, 41
alias_loop:
    divu t2, s2, s2        # late result, constant quotient one
    addi t2, t2, -1        # exact scratch alias after the divide
    add t2, t2, s0
    li s4, 0x2468
    sd s4, 0(t2)
    ld t3, 0(s0)
    li t4, 0x2468
    bne t3, t4, fail
    addi s2, s2, 1
    bltu s2, s3, alias_loop

    # Repeat with a partial overlap: byte store at +1 must merge with the
    # old word, and the following LD must return the merged little-endian value.
    li s2, 1
    li s3, 41
partial_loop:
    divu t2, s2, s2        # late result, constant quotient one
    addi t2, t2, 0         # byte at scratch+1
    add t2, t2, s0
    li t4, 0x1122334455667788
    sd t4, 0(s0)
    li t4, 0xaa
    sb t4, 0(t2)              # address is deliberately late; byte overlaps LD
    ld t3, 0(s0)
    li t4, 0x112233445566aa88
    bne t3, t4, fail
    addi s2, s2, 1
    bltu s2, s3, partial_loop
    j pass
fail:
    li t0, 3
    j publish
pass:
    li t0, 1
publish:
    la t1, tohost
    sd t0, 0(t1)
1:  j 1b
.section .tohost,"aw"
.balign 8
tohost: .dword 0
fromhost: .dword 0
.section .data,"aw"
.balign 64
scratch: .zero 4352
''',
"fault_suppression": r'''
.option norvc
.option norelax
.section .text.init,"ax"
.globl _start,tohost,fromhost
_start:
    la t0, handler
    csrw mtvec, t0
    la s0, scratch
    li s1, 0
    li s2, 48
    li s3, 0x80010000
    li s5, 0
fault_loop:
    # A younger same-PC load and dependent store follow the faulting store.
    # No speculative prediction may make either younger effect architectural.
    li t0, 0x55
faulting_store:
    sd t0, 0(s3)
fault_after:
    ld t1, 0(s0)
    sd t1, 8(s0)
    addi s1, s1, 1
    bltu s1, s2, fault_loop
    ld t1, 8(s0)
    bnez t1, fail
    li t0, 48
    bne s5, t0, fail
    li t0, 1
    j publish
fail:
    li t0, 3
publish:
    la t1, tohost
    sd t0, 0(t1)
1:  j 1b
handler:
    csrr t0, mcause
    li t1, 7
    bne t0, t1, fail
    csrr t0, mtval
    li t1, 0x80010000
    bne t0, t1, fail
    csrr t0, mepc
    la t1, faulting_store
    bne t0, t1, fail
    addi s5, s5, 1
    la t0, fault_after
    csrw mepc, t0
    mret
.section .tohost,"aw"
.balign 8
tohost: .dword 0
fromhost: .dword 0
.section .data,"aw"
.balign 8
scratch: .dword 0,0
'''
}

# Feed a stable value into a store address, then break the pattern.
# The old location must still contain the index of the last *correct*
# store to that location. A wrong speculative write would damage it.
PROGRAMS["broken_value"] = r'''
.option norvc
.option norelax
.section .text.init,"ax"
.globl _start,tohost,fromhost
_start:
    la s0, values
    la s1, result
    li s2, 0
    li s3, 48
    li s4, 32
1:  divu t0, s2, s4
    slli t0, t0, 3
    add t0, t0, s0
    ld t1, 0(t0)
    slli t2, t1, 3
    add t2, t2, s1
    sd s2, 0(t2)
    addi s2, s2, 1
    bltu s2, s3, 1b
    fence rw,rw
    li a0, 3
    ld t1, 56(s1)
    li t2, 31
    bne t1,t2,2f
    ld t1, 104(s1)
    li t2, 47
    bne t1,t2,2f
    li a0, 1
2:  la t1,tohost
    sd a0,0(t1)
3:  j 3b
.section .tohost,"aw"
.balign 8
tohost: .dword 0
fromhost: .dword 0
.section .data,"aw"
.balign 64
values: .dword 7,13
result: .zero 128
'''

# A trained immediate producer initially aliases exactly. On trip 32 it
# writes another word with the same bits. A value-only check would pass.
PROGRAMS["false_link"] = r'''
.option norvc
.option norelax
.section .text.init,"ax"
.globl _start,tohost,fromhost
_start:
    la s0, words
    li s1, 0
    li s2, 0
    li s3, 48
    li s4, 7
    li s5, 32
1:  divu t0, s2, s5
    slli t0, t0, 3
    add t0, t0, s0
    sd s4, 0(t0)
    ld t1, 0(s0)
    add s1, s1, t1
    addi s2, s2, 1
    bltu s2,s3,1b
    fence rw,rw
    li a0,3
    li t2,336
    bne s1,t2,2f
    ld t1, 8(s0)
    bne t1,s4,2f
    li a0,1
2:  la t1,tohost
    sd a0,0(t1)
3:  j 3b
.section .tohost,"aw"
.balign 8
tohost: .dword 0
fromhost: .dword 0
.section .data,"aw"
.balign 64
words: .dword 0,0
'''


# Train at one load PC, then change its address to the denied word. A
# correct prediction of zero cannot override the load access fault.
PROGRAMS["trained_fault"] = r'''
.option norvc
.option norelax
.section .text.init,"ax"
.globl _start,tohost,fromhost
_start:
    la t0, handler
    csrw mtvec, t0
    la s0, words
    li s1, 0
    li s2, 32
    li s3, 0x80010000
    sub s3,s3,s0
    li s5, 48
1:  divu t0,s1,s2
    mul t0,t0,s3
    add t0,s0,t0
    li s6, 0x721
guarded:
    ld s6,0(t0)
    add t1,s0,s6
    sd s1,8(t1)
    addi s1,s1,1
    bltu s1,s5,1b
fail:
    li a0,3
    j out
handler:
    csrr t0,mcause
    li t1,5
    bne t0,t1,fail
    csrr t0,mtval
    li t1,0x80010000
    bne t0,t1,fail
    csrr t0,mepc
    la t1,guarded
    bne t0,t1,fail
    bne s1,s2,fail
    li t2,0x721
    bne s6,t2,fail
    ld t0,8(s0)
    li t1,31
    bne t0,t1,fail
    li a0,1
out:
    la t0,tohost
    sd a0,0(t0)
2:  j 2b
.section .tohost,"aw"
.balign 8
tohost: .dword 0
fromhost: .dword 0
.section .data,"aw"
.balign 64
words: .dword 0,0
'''


def check(ok, why):
    if not ok:
        raise ValueError(why)


def main():
    parser = ArgumentParser(description=__doc__)
    parser.add_argument('sim',type=Path)
    parser.add_argument('out',type=Path)
    parser.add_argument('--direct', action='store_true')
    parser.add_argument('--case', choices=tuple(PROGRAMS))
    args = parser.parse_args()
    args.out.mkdir(parents=True,exist_ok=True)
    for name,program in PROGRAMS.items():
        if args.case and args.case != name:
            continue
        asm,elf,ref = [args.out/(name+suffix) for suffix in ('.S','.elf','.spike')]
        asm.write_text(program)
        run('clang','--target=riscv64-unknown-elf','-march=rv64gc','-mabi=lp64d',
            '-nostdlib','-fuse-ld=lld',f'-Wl,-T,{FIX / "link.ld"}',asm,'-o',elf)
        run('spike','--isa=rv64gc','--priv=msu','-m0x80000000:0x10000',
            '--log-commits',f'--log={ref}',elf)
        for wait in (0,5):
            for mode in range(4):
                tag = f'{name}-{wait}-{mode}'
                trace,log = [args.out/(tag+suffix) for suffix in ('.trace','.log')]
                cmd = [args.sim,'--elf',elf,'--wait',str(wait),'--trace',trace,'--cycles','200000']
                if args.direct:
                    cmd += ['--direct']
                if name in ('fault_suppression','trained_fault'):
                    cmd += ['--deny-word','0x80010000']
                env = dict(os.environ,SUMMIT_RELAY=str(mode))
                for key in ('SUMMIT_DIRECT','SUMMIT_REREAD'):
                    env.pop(key,None)
                with log.open('w') as fd:
                    sp.run(cmd,check=True,env=env,stdout=fd,stderr=fd,timeout=90)
                count = compare(ref,trace)
                data = log.read_text()
                check('exit=1 visible=1' in data and
                      ('mode=direct' if args.direct else 'mode=terrace') in data,tag)
                line, = [s for s in data.splitlines() if s.startswith('relay h=0 ')]
                v = {k:int(x) for k,x in re.findall(r'(\w+)=(\d+)',line)}
                check(v['policy']==mode and (mode&1 or v['vp']==0)
                      and (mode&2 or v['mr']==0), tag)
                check(v['vp']+v['mr']==sum(v[k] for k in
                      ('okV','okR','wrongV','wrongR','discarded')),tag)
                if name=='broken_value' and mode&1:
                    check(v['okV'] and v['wrongV'] and v['consumers'],(tag,v))
                if name=='false_link' and mode&2:
                    check(v['okR'] and v['wrongR'] and v['alias'] and v['consumers'],(tag,v))
                if name=='trained_fault':
                    check('cause=5 tval=80010000' in data and 'traps=1,0' in data,tag)
                    if mode&1:
                        check(v['okV'] and v['consumers'] and v['discarded'],(tag,v))
                print(tag,count,'matched',line,flush=True)


if __name__=='__main__':
    main()
