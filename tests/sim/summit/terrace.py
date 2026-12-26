#!/usr/bin/env python3
"""Exercise the hierarchy on real RV64GC streams through HTIF under waits."""
from argparse import ArgumentParser
from pathlib import Path
import subprocess
from regression import FIX, compare

FOOTPRINTS = (32, 80, 96, 128, 512, 3072, 6144, 8192)

COMMON = r'''
.option norvc
.option norelax
.section .text.init,"ax"
.globl _start,tohost,fromhost
_start:
'''
END = r'''
    li t0,1
    j stop
fail:
    li t0,3
stop:
    la t1,tohost
    sd t0,0(t1)
1:  j 1b
.section .tohost,"aw"
.balign 8
tohost: .dword 0
fromhost: .dword 0
'''


def body_for(case, footprint):
    if case == "subword":
        return r'''
    la s0,words
    li t0,0x1122334455667788
    sd t0,0(s0)
    li t0,0xaa
    sb t0,1(s0)
    li t0,0xbeef
    sh t0,2(s0)
    li t0,0xcafebabe
    sw t0,4(s0)
    lbu t1,1(s0)
    li t2,0xaa
    bne t1,t2,fail
    lhu t1,2(s0)
    li t2,0xbeef
    bne t1,t2,fail
    lwu t1,4(s0)
    li t2,0xcafebabe
    bne t1,t2,fail
    ld t1,0(s0)
    li t2,0xcafebabebeefaa88
    bne t1,t2,fail
'''
    if case in ("evict96", "evict2m", "spill"):
        capacity, ways = (96 * 1024, 6) if case == "evict96" else (2 * 1024 * 1024, 8)
        stride, count = capacity // ways, ways + 1
        if case == "spill":
            # Exceed even the combined 6+8+8 ways at one index.
            stride, count = 512 * 1024, 32
        lines = [f"    li t3,{i*stride}\n    add t4,s0,t3\n    li t0,{i+1}\n    sd t0,0(t4)\n" for i in range(count)]
        lines += [f"    li t3,{i*stride}\n    add t4,s0,t3\n    ld t1,0(t4)\n    li t2,{i+1}\n    bne t1,t2,fail\n" for i in range(count)]
        return "    la s0,arena\n" + "".join(lines)
    if case == "selfmod":
        return r'''
    la s0,patchpoint
    jalr ra,0(s0)
    li t1,1
    bne a0,t1,fail
    li t0,0x00700513
    sw t0,0(s0)
    fence.i
    jalr ra,0(s0)
    li t1,7
    bne a0,t1,fail
    li t0,0x01100513
    sw t0,0(s0)
    fence.i
    jalr ra,0(s0)
    li t1,17
    bne a0,t1,fail
    j done_case
.balign 64
patchpoint:
    addi a0,zero,1
    ret
done_case:
'''
    if case == "ports":
        # Different 64-byte line banks and different aligned-word banks.
        return r'''
    la s0,words
    li t0,42
    sd t0,0(s0)
    sd t0,72(s0)
    sd t0,144(s0)
    sd t0,216(s0)
    li t1,128
1:
    .rept 16
    ld a0,0(s0)
    ld a1,72(s0)
    ld a2,144(s0)
    ld a3,216(s0)
    sd t0,288(s0)
    sd t0,360(s0)
    .endr
    addi t1,t1,-1
    bnez t1,1b
    ld a4,288(s0)
    ld a5,360(s0)
    bne a4,t0,fail
    bne a5,t0,fail
'''
    if case == "forward":
        return r'''
    la s0,words
    li s1,0
    li s2,0
    li s3,256
loop_independent:
    addi t0,s2,1
    slli t1,s2,3
    add t1,s0,t1
    sd t0,0(t1)
    ld t2,0(t1)
    add s1,s1,t2
    addi s2,s2,1
    bltu s2,s3,loop_independent
    li t0,32896
    bne s1,t0,fail
'''
    if case == "chase":
        nlines = footprint * 1024 // 64
        return f'''
    # Initialize a circular list spanning every cache line in the chosen
    # footprint. The initialization and traversal each have fixed bounds.
    la s0,chase_area
    li s1,{nlines}
    li s2,0
init_chase:
    addi t0,s0,64
    sd t0,0(s0)
    addi s0,s0,64
    addi s2,s2,1
    bltu s2,s1,init_chase
    la t0,chase_area
    sd t0,-64(s0)
    la s0,chase_area
    li s1,{nlines}
chase_loop:
    ld s0,0(s0)
    addi s1,s1,-1
    bnez s1,chase_loop
    la t0,chase_area
    bne s0,t0,fail
'''
    raise ValueError(case)


def run(*argv, timeout=120):
    subprocess.run([str(x) for x in argv], check=True, timeout=timeout)


def main():
    p = ArgumentParser(description=__doc__)
    p.add_argument("--out", type=Path, required=True)
    p.add_argument("--case", choices=("subword", "evict96", "evict2m", "spill", "selfmod", "forward", "ports", "chase"), required=True)
    p.add_argument("--footprint-kib", type=int, choices=FOOTPRINTS, default=512,
                   help="chase footprint; used only with --case chase")
    p.add_argument("--sim", type=Path, help="optional SummitNyte executable for harness comparison")
    p.add_argument("--wait", type=int, nargs="+", default=[0, 5])
    p.add_argument("--cycles", type=int, default=40_000_000)
    p.add_argument("--timeout", type=int, default=1200, help="host seconds per simulated case")
    a = p.parse_args()
    a.out.mkdir(parents=True, exist_ok=True)
    name = a.case + (f"-{a.footprint_kib}k" if a.case == "chase" else "")
    src, elf, ref = (a.out / f"{name}{suffix}" for suffix in (".S", ".elf", ".spike"))
    src.write_text(COMMON + body_for(a.case, a.footprint_kib) + END)
    if a.case in ("subword", "forward", "ports"):
        src.write_text(src.read_text() + '\n.section .data,"aw"\n.balign 64\nwords: .space 2048\n')
    elif a.case in ("evict96", "evict2m", "spill"):
        src.write_text(src.read_text() + '\n.section .bss,"aw",@nobits\n.balign 64\narena: .space 0x1000000\n')
    elif a.case == "chase":
        src.write_text(src.read_text() + f'\n.section .bss,"aw",@nobits\n.balign 64\nchase_area: .space {a.footprint_kib * 1024}\n')
    run("clang", "--target=riscv64-unknown-elf", "-march=rv64gc", "-mabi=lp64d",
        "-nostdlib", "-fuse-ld=lld", f"-Wl,-T,{FIX / 'link.ld'}", src, "-o", elf)
    run("spike", "--isa=rv64gc", "--priv=msu", "-m256", "--log-commits", f"--log={ref}", elf)
    print(f"built {elf}; Spike reference {ref}")
    if a.sim:
        for wait in a.wait:
            trace = a.out / f"{name}.wait{wait}.trace"
            run(a.sim, "--elf", elf, "--wait", wait,
                "--trace", trace, "--cycles", a.cycles, timeout=a.timeout)
            print(f"PASS {name} wait={wait} matched={compare(ref, trace)}", flush=True)


if __name__ == "__main__":
    main()
