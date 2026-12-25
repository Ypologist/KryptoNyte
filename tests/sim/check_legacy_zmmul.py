#!/usr/bin/env python3
"""Run the aligned C diagnostic on the original single-issue barrel and ZeroNyte adapters."""
import argparse
import csv
from hashlib import sha256
from itertools import accumulate
import os
from pathlib import Path
import re
import subprocess as sp
import sys

SIM = Path(__file__).resolve().parent
ROOT = SIM.parents[1]
SRC = ROOT / "rtl/DuoIssueNyte/rv32i/src/test/resources"
LINK = ROOT / "tests/riscof/zeronyte/env/link.ld"
sys.path.insert(0, str(ROOT / "tests/riscof"))
from issue_trace import spike_records, tohost_address

CORES = dict(zero=("zeronyte_zmmul", 1), cache=("zeronyte_zmmul_cache", 1),
             tetra=("tetranyte_zmmul", 4), octo=("octonyte_zmmul", 8))
X = (2, -3, 4, 9, 12, -7, 8, -5, 0, 5, 19, -6, 2, 17, -1, 3)
Y = (7, 3, 5, 1, 4, 8, 10, 2, 9, 3, 15, 7, 13, 9, 10, 4)


def reference(folder, fixture, arch):
    src = [SRC / (fixture + ".S")]
    dot = fixture == "legacy_dot"
    if dot:
        src += [SRC / (fixture + ".c"), "-lgcc"]
    out = folder / (fixture + "-" + arch)
    out.mkdir(parents=True, exist_ok=True)
    gcc = os.environ.get("RISCV_TOOLCHAIN_PREFIX", "riscv64-unknown-elf-") + "gcc"
    elf, ref, log = (out / f for f in ("test.elf", "spike.sig", "spike.log"))
    sp.run([gcc, "-march=" + arch, "-mabi=ilp32", "-O1", "-nostdlib", "-msmall-data-limit=0",
            "-mno-relax", "-ffreestanding", "-T", LINK, *src, "-o", elf], check=True)
    sp.run(["spike", "--isa=" + arch, "--log-commits", "--log=" + str(log),
            "+signature=" + str(ref), "+signature-granularity=4", elf], check=True, timeout=30)
    with log.open() as f:
        commits = list(spike_records(f, tohost_address(elf)))
    if dot:
        expected = list(accumulate(a * b for a, b in zip(X, Y)))
        if [int(w, 16) for w in ref.read_text().split()] != [x & 0xffffffff for x in expected]:
            raise ValueError(f"incorrect prefix sum in {ref}")
        muls = sum(word & 0xfe00707f == 0x02000033 for _, word, _, _ in commits)
        if muls != (16 if arch == "rv32i_zmmul" else 0):
            raise ValueError(f"unexpected product count {muls}")
    return out, elf, ref, len(commits)


def run(out, elf, ref, core, h):
    name, n = CORES[core]
    mask = ["--thread-mask", str(1 << h)] if n > 1 else []
    sig, log = [out / f"{core}.{h}.{ext}" for ext in ("sig", "log")]
    sig.unlink(missing_ok=True)
    sp.run([SIM / "build" / (name + "_sim"), "--elf", elf, "--signature", sig,
            "--log", log, "--max-cycles", "1000000", *mask], check=True, timeout=45)
    if sig.read_bytes() != ref.read_bytes():
        raise ValueError(f"signature mismatch in {sig}")
    cycles = [int(x, 16) for x in re.findall(r"^cycle=0x([0-9a-fA-F]+)", log.read_text(), re.M)]
    if not cycles or cycles != list(range(len(cycles))):
        raise ValueError(f"missing cycle in {log}")
    return len(cycles)


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("output", type=Path)
    p.add_argument("cores", nargs="+", choices=CORES)
    args = p.parse_args()
    rows = []
    for fixture, arch in (("mul_hazards", "rv32i_zmmul"), ("legacy_dot", "rv32i"),
                          ("legacy_dot", "rv32i_zmmul")):
        out, elf, ref, count = reference(args.output, fixture, arch)
        for core in args.cores:
            for h in range(CORES[core][1]):
                clocks = run(out, elf, ref, core, h)
                rows.append(dict(core=core, thread=h, program=fixture, isa=arch, spike_retired=count,
                                 cycles=clocks, image=sha256(elf.read_bytes()).hexdigest(),
                                 signature=sha256(ref.read_bytes()).hexdigest()))
    with (args.output / "legacy.csv").open("w", newline="") as stream:
        writer = csv.DictWriter(stream, fieldnames=rows[0], lineterminator="\n")
        writer.writeheader()
        writer.writerows(rows)
    print(f"Verified {len(rows)} single-active-context runs against Spike")


if __name__ == "__main__":
    main()
