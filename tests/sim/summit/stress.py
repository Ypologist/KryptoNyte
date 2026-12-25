#!/usr/bin/env python3
"""Construct fixed RV64 workloads for boundary, issue and memory probes."""
import argparse
from pathlib import Path
from regression import FIX, compare, run

PRE = """.option norvc
.section .text.init,"ax"
.global _start, tohost, fromhost
_start:
    la s0, data
    li s1, 1
    li s2, 2
    li s3, 3
    li s4, 4
    li s5, 5
    li s6, 6
"""
END = """
    li t0, 1
    j stop
fail:
    li t0, 3
stop:
    la t1, tohost
    sd t0, 0(t1)
1:  j 1b
.section .tohost,"aw"
.balign 8
tohost: .dword 0
fromhost: .dword 0
.section .data,"aw"
.balign 64
data: .dword 1,2,3,4,5,6,7,8
"""


def repeat(line, n, lanes=8):
    return f"    .rept {n}\n" + "".join(
        "    " + line.format(i=24+k, b=8*k) + "\n" for k in range(lanes)) + "    .endr\n"


def verify(value, n=8):
    return f"    li t0,{value}\n" + "".join(f"    bne x{24+k},t0,fail\n" for k in range(n))


cases = {
    "alu": repeat("addi x{i},x{i},1", 1024) + verify(1024),
    "mul": repeat("mul x{i},s4,s5", 256) + verify(20),
    "chain": repeat("addi x24,x24,1", 128) + verify(1024,1),
    "memory": repeat("ld x{i},{b}(s0)",256) + "".join(
        f"    li t0,{k+1}\n    bne x{24+k},t0,fail\n" for k in range(8)),
    "stores": repeat("sd s4,{b}(s0)",128) + repeat("ld x{i},{b}(s0)",1) + verify(4),
    "branches": repeat("beq s2,s3,1f\n1:",128),
    "recovery": """
    la t0, handle
    csrw mtvec, t0
    sd s2, 8(s0)
    div t0,s6,s3
    beq t0,s2,safe
    sd s3,8(s0)
    jal ra,fail
safe:
    ld t0,8(s0)
    bne t0,s2,fail
    sd s4,16(s0)
bad:
    sd s5,1(s0)
    sd s6,16(s0)
    j fail
handle:
    csrr t0, mcause
    bne t0,s6,fail
    csrr t0, mepc
    la t1,bad
    bne t0,t1,fail
    csrr t0,mtval
    addi t1,s0,1
    bne t0,t1,fail
    ld t0,16(s0)
    bne t0,s4,fail
    la t0,success
    csrw mepc,t0
    mret
success:
""",
}
if __name__ == "__main__":
    opt = argparse.ArgumentParser()
    opt.add_argument('out', type=Path)
    opt.add_argument('sim', type=Path, nargs='+')
    args = opt.parse_args()
    args.out.mkdir(parents=True, exist_ok=True)
    for name,body in cases.items():
        stem = args.out / name
        src, elf, events = [stem.with_suffix(s) for s in ('.S','.elf','.ref')]
        src.write_text(PRE + body + END)
        run('clang','--target=riscv64-unknown-elf','-march=rv64gc','-mabi=lp64d',
            '-nostdlib','-fuse-ld=lld',f'-Wl,-T,{FIX / "link.ld"}',src,'-o',elf)
        run('spike','--isa=rv64gc','-m256','--priv=msu','--log-commits',f'--log={events}',elf)
        for sim in args.sim:
            for delay in [0,5]:
                trace = args.out / f"{name}-{sim.name}-{delay}.trace"
                print(name,sim.name,delay,flush=True)
                run(sim,'--elf',elf,'--wait',str(delay),'--trace',trace,'--cycles','500000')
                compare(events,trace)
