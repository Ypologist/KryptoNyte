#!/usr/bin/env python3
"""Generate a deterministic loop-free RV32I_Zmmul LSU/ALU stress ELF source."""
from pathlib import Path
import sys

OUT = Path(sys.argv[1])
REGS = [*(f"t{i}" for i in range(7)), *(f"s{i}" for i in range(2, 12)), *(f"a{i}" for i in range(8))]
assert len(REGS) == 25
lines = [
    "    .option norvc",
    '    .section .text.init,"ax",@progbits',
    "    .globl rvtest_entry_point",
    "rvtest_entry_point:",
    "    lui     s0, %hi(independent_words)",
    "    addi    s0, s0, %lo(independent_words)",
    "    lui     gp, %hi(begin_signature)",
    "    addi    gp, gp, %lo(begin_signature)",
]

def emit_snapshot(regs):
    for reg in regs:
        lines.append(f"    sw      {reg}, 0(gp)")
        lines.append("    addi    gp, gp, 4")

def roi(name, body):
    lines.append(f"    .globl {name}_begin")
    lines.append(f"{name}_begin:")
    lines.extend(body)
    lines.append(f"    .globl {name}_end")
    lines.append(f"{name}_end:")

# 128 fixed-address loads; destination registers cycle, addresses do not depend.
roi("independent_loads", [f"    lw      {REGS[i % len(REGS)]}, {4*i}(s0)" for i in range(128)])
emit_snapshot(REGS)
# 128 dependent loads: each loaded pointer supplies the next effective address.
lines += ["    lui     s0, %hi(pointer_chain)", "    addi    s0, s0, %lo(pointer_chain)"]
roi("dependent_loads", ["    lw      s0, 0(s0)" for _ in range(128)])
lines.append("    addi    sp, s0, 0")
emit_snapshot(["sp"])
# 128 consecutive load-use pairs, preserving one immediate ALU consumer per load.
lines += ["    lui     s0, %hi(independent_words)", "    addi    s0, s0, %lo(independent_words)"]
body = []
for i in range(128):
    r = REGS[i % len(REGS)]
    body += [f"    lw      {r}, {4*i}(s0)", f"    addi    {r}, {r}, 5"]
roi("load_use", body)
emit_snapshot(REGS)
# Matching count of independent ALU operations, over the same rotating destinations.
lines += ["    addi    s0, x0, 7", "    addi    s1, x0, 11"]
roi("independent_alu", [f"    add     {REGS[i % len(REGS)]}, s0, s1" for i in range(128)])

emit_snapshot(REGS)

lines += [
    "    lui     t0, %hi(tohost)",
    "    addi    t0, t0, %lo(tohost)",
    "    addi    t1, x0, 1",
    "    sw      t1, 0(t0)",
    "1:  jal     x0, 1b",
    '    .section .tohost,"aw",@progbits',
    "    .align 3",
    "    .globl tohost",
    "    .globl fromhost",
    "tohost:   .dword 0",
    "fromhost: .dword 0",
    '    .section .data,"aw",@progbits',
    "    .align 2",
    "independent_words:",
]
lines += [f"    .word 0x{0x10000000+i:08x}" for i in range(128)]
lines += ["    .align 2", "pointer_chain:"]
lines += [f"    .word pointer_chain + {4*((i+1)%128)}" for i in range(128)]
lines += ["    .globl begin_signature", "    .globl end_signature", "begin_signature:"]
lines += ["    .word 0" for _ in range(25+1+25+25)]
lines += ["end_signature:"]
# Document signatures computed from the exact last writer to each rotating register.
independent = [0x10000000 + (r + ((127-r)//25)*25) for r in range(25)]
load_use = [v + 5 for v in independent]
alu = [18] * 25
signature = independent + [0x80002200] + load_use + alu
assert len(signature) == 76
lines += ["", "# Expected Spike signature words (76 words, in order):"]
for i in range(0, len(signature), 4):
    lines.append("# " + " ".join(f"{v:08x}" for v in signature[i:i+4]))
OUT.write_text("\n".join(lines) + "\n")
print(OUT)
print("expected_signature=" + " ".join(f"{v:08x}" for v in signature))
