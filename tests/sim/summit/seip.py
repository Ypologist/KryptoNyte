#!/usr/bin/env python3
"""Directed checks for the machine-visible supervisor external pending bit."""
from argparse import ArgumentParser
from pathlib import Path
import re
import subprocess as sp

from regression import FIX, run


CODE = r"""
.option norvc
.option norelax
.section .text.init,"ax"
.globl _start,tohost,fromhost
_start:
    # Keep MIE disabled throughout. Prepare hart 0's supervisor PLIC context
    # (source 10 is the simulation UART's THRE interrupt).
    li t0, 1
    li t1, 0x0c000028
    sw t0, 0(t1)             # source 10 priority
    li t0, 1024
    li t1, 0x0c002080
    sw t0, 0(t1)             # hart 0 supervisor enable
    li t0, 0
    li t1, 0x0c201000
    sw t0, 0(t1)             # hart 0 supervisor threshold
    li t1, 0x10000001
    li t0, 2
    sb t0, 0(t1)             # UART IER.THRE -> external SEIP

    li t0, 0x200
    csrr t1, mip
    and t1, t1, t0
    beqz t1, fail1           # external SEIP must be visible in mip

    # CSRRS of a writable, unrelated pending field must not capture the
    # read-only external level as software SEIP.
    li t0, 32
    csrrs t2, mip, t0
    andi t2, t2, 0x200
    beqz t2, fail1
    li t1, 0x10000001
    sb zero, 0(t1)           # drop the external level
    csrr t2, mip
    andi t2, t2, 0x200
    bnez t2, fail2

    # Repeat the visibility/no-latch check for CSRRC.
    li t1, 0x10000001
    li t0, 2
    sb t0, 0(t1)
    li t0, 32
    csrrc t2, mip, t0
    andi t2, t2, 0x220
    li t3, 0x220             # software STIP and external SEIP
    bne t2, t3, fail10
    li t1, 0x10000001
    sb zero, 0(t1)
    csrr t2, mip
    andi t2, t2, 0x220
    bnez t2, fail3

    # CSRRW must also leave no software SEIP behind when the source is
    # asserted at read time and the written value names only STIP.
    li t1, 0x10000001
    li t0, 2
    sb t0, 0(t1)
    li t0, 32
    csrrw t2, mip, t0
    andi t2, t2, 0x200
    beqz t2, fail4           # CSR read result includes the external level
    li t1, 0x10000001
    sb zero, 0(t1)
    csrr t2, mip
    andi t2, t2, 0x200
    bnez t2, fail5

    # Check software-controlled SEIP through set, clear and CSRRW operations.
    li t0, 0x200
    csrs mip, t0
    csrr t1, mip
    and t1, t1, t0
    beqz t1, fail6
    csrc mip, t0
    csrr t1, mip
    and t1, t1, t0
    bnez t1, fail7
    csrw mip, t0
    csrr t1, mip
    and t1, t1, t0
    beqz t1, fail8
    csrw mip, zero
    csrr t1, mip
    and t1, t1, t0
    bnez t1, fail9

    li a0, 1
    j publish
fail1: li a0, 3; j publish
fail2: li a0, 4; j publish
fail3: li a0, 5; j publish
fail4: li a0, 6; j publish
fail5: li a0, 7; j publish
fail6: li a0, 8; j publish
fail7: li a0, 9; j publish
fail8: li a0, 10; j publish
fail9: li a0, 11; j publish
fail10: li a0, 12
publish:
    la t0, tohost
    sd a0, 0(t0)
1:  j 1b
.section .tohost,"aw"
.balign 8
tohost: .dword 0
fromhost: .dword 0
"""


def main():
    p = ArgumentParser()
    p.add_argument("sim", type=Path)
    p.add_argument("out", type=Path)
    args = p.parse_args()
    args.out.mkdir(exist_ok=True, parents=True)
    src = args.out / "seip.S"
    elf = args.out / "seip.elf"
    src.write_text(CODE)
    run("clang", "--target=riscv64-unknown-elf", "-march=rv64gc", "-mabi=lp64d",
        "-nostdlib", "-fuse-ld=lld", f"-Wl,-T,{FIX / 'link.ld'}", src, "-o", elf)
    failures = []
    for delay in (0, 5):
        prefix = args.out / f"wait{delay}"
        trace = prefix.with_suffix(".txt")
        log = prefix.with_suffix(".log")
        with log.open("w") as fd:
            result = sp.run([args.sim, "--harts", "1", "--elf", elf, "--wait", str(delay),
                             "--cycles", "200000", "--trace", trace],
                            stdout=fd, stderr=sp.STDOUT, timeout=240)
        text = log.read_text()
        m = re.search(r"\bexit=([0-9a-f]+)", text)
        code = int(m[1], 16) if m else None
        if result.returncode or code != 1 or not re.search(r" traps=0(?:,0)? ", text):
            failures.append((delay, result.returncode, code, log))
            print("wait", delay, "FAIL", f"exit={code}", f"log={log}")
        else:
            print("wait", delay, "PASS", "exit=1")
    if failures:
        detail = "; ".join(f"wait={w} rc={rc} exit={code} log={log}"
                            for w, rc, code, log in failures)
        raise RuntimeError("SEIP regression failed: " + detail)


if __name__ == "__main__":
    main()
