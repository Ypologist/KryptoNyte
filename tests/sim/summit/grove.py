#!/usr/bin/env python3
"""Exercise Grove branch prediction and recovery against Spike on RV64GC."""
from argparse import ArgumentParser
from pathlib import Path
from typing import Optional
import os
import re
import subprocess as sp

from regression import FIX, compare, run

PROGRAM = r'''
.option norelax
.option rvc
.section .text.init,"ax"
.globl _start,tohost,fromhost
_start:
    la s0, scratch
    li s1, 0                  # iteration
    li s2, 96                 # bound
    li s3, 0                  # correlated history accumulator
    li s4, 0                  # taken count
    li s5, 0                  # not-taken count
    li s6, 0                  # calls returned
    li s7, 0                  # checksum
loop:
    # A repeating but nontrivial sequence of outcomes, with a second branch
    # correlated to prior outcomes. Both branch PCs see mixed histories.
    andi t0, s1, 7
    li t1, 0
    beq t0, t1, pattern_taken
    addi s5, s5, 1
    j pattern_join
pattern_taken:
    addi s4, s4, 1
pattern_join:
    srli t2, s3, 1
    andi t2, t2, 1
    andi t3, s1, 1
    xor t2, t2, t3
    beqz t2, correlated_nt
    addi s3, s3, 3
    j correlated_join
correlated_nt:
    addi s3, s3, 1
correlated_join:
    # Compressed branch on a compact-register operand; one taken outcome then
    # a long not-taken run drives recovery behind this static PC.
    c.beqz s1, compressed_nt
    addi s7, s7, 5
    j compressed_join
compressed_nt:
    addi s7, s7, 2
compressed_join:
    # This branch stores only on iteration zero. Later not-taken outcomes can
    # expose a stale taken prediction without permitting a wrong-path write.
    beqz s1, first_store
    j after_first_store
first_store:
    addi t4, s1, 0x357
    sd t4, 0(s0)
after_first_store:
    # Nested direct/indirect calls exercise return and redirect recovery.
    jal ra, outer
    addi s6, s6, 1
    addi s1, s1, 1
    bltu s1, s2, loop

    li t0, 96
    bne s6, t0, fail
    li t0, 12
    bne s4, t0, fail
    li t0, 84
    bne s5, t0, fail
    li t0, 573
    bne s7, t0, fail
    # A branch whose taken destination is exactly the fall-through PC.
    beq zero, zero, same_pc
same_pc:
    li s1, 0
    c.beqz s1, same_halfword
same_halfword:
    # Wrong-path store must never alter this word when the preceding guard fails.
    li t0, 0
    bnez t0, bad_store
    j after_guard
bad_store:
    li t1, 0xdead
    sd t1, 0(s0)
after_guard:
    ld t1, 0(s0)
    li t2, 0x357
    bne t1, t2, fail
    j pass

outer:
    jal t0, inner
    jalr zero, 0(ra)
inner:
    addi s7, s7, 1
    jalr zero, 0(t0)

fail:
    li a0, 3
    j publish
pass:
    li a0, 1
publish:
    la t0, tohost
    sd a0, 0(t0)
1:  j 1b
.section .tohost,"aw"
.balign 8
tohost: .dword 0
fromhost: .dword 0
.section .data,"aw"
.balign 8
scratch: .dword 0
'''


def exercise(sim: Path, out: Path, direct: bool, relay: Optional[str], fold: Optional[str]):
    asm, elf, ref = (out / f"branch_history{ext}" for ext in (".S", ".elf", ".spike"))
    asm.write_text(PROGRAM)
    run("clang", "--target=riscv64-unknown-elf", "-march=rv64gc", "-mabi=lp64d",
        "-nostdlib", "-fuse-ld=lld", f"-Wl,-T,{FIX / 'link.ld'}", asm, "-o", elf)
    run("spike", "--isa=rv64gc", "--priv=msu", "-m256", "--log-commits", f"--log={ref}", elf)

    for grove in range(3):
        for wait in (0, 5):
            tag = f"branch_history-g{grove}-w{wait}"
            trace, log = out / f"{tag}.trace", out / f"{tag}.log"
            env = dict(os.environ, SUMMIT_GROVE=str(grove))
            for flag in ("SUMMIT_DIRECT", "SUMMIT_REREAD", "TERRACE_GU"):
                env.pop(flag, None)
            for key, value in (("SUMMIT_RELAY", relay), ("SUMMIT_FOLD", fold)):
                if value is None:
                    env.pop(key, None)
                else:
                    env[key] = value
            cmd = [sim, "--elf", elf, "--wait", str(wait), "--trace", trace, "--cycles", "200000"]
            if direct:
                cmd.append("--direct")
            with log.open("w") as fd:
                sp.run(cmd, env=env, stdout=fd, stderr=fd, timeout=90, check=True)
            count = compare(ref, trace)
            data = log.read_text()
            if "exit=1 visible=1" not in data:
                raise AssertionError(f"{tag}: simulation did not publish success")
            row, = (x for x in data.splitlines() if x.startswith("grove h=0 "))
            stats = {k:int(v) for k,v in re.findall(r"(\w+)=(\d+)",row)}
            # 96 iterations with five conditionals, then eight more.
            # Taken: 12 pattern, 48 correlated, once each compressed arm
            # and store, 95 loop backs, two taken-to-fall-through cases.
            if (stats['policy'] != grove or stats['branches'] != 488 or stats['taken'] != 159 or
                    stats['wrong'] == 0 or not 0 < stats['trained'] <= stats['branches'] or
                    not stats['repaired'] or not stats['provider']):
                raise ValueError(row)
            print(tag, count, "architectural events matched", row, flush=True)


if __name__ == "__main__":
    parser = ArgumentParser(description=__doc__)
    parser.add_argument("sim", type=Path)
    parser.add_argument("out", type=Path)
    parser.add_argument("--direct", action="store_true")
    parser.add_argument("--relay", help="optional SUMMIT_RELAY value")
    parser.add_argument("--fold", help="optional SUMMIT_FOLD value")
    args = parser.parse_args()
    args.out.mkdir(parents=True, exist_ok=True)
    exercise(args.sim, args.out, args.direct, args.relay, args.fold)
