#!/usr/bin/env python3
"""Small black-box retirement/throughput check for issue-study simulators."""

from __future__ import annotations

import argparse
import csv
from hashlib import sha256
from itertools import groupby
import re
import struct
import subprocess
from pathlib import Path

TOHOST = 0x80040000
BASE = 0x80000000


def addi(rd: int, rs1: int, imm: int) -> int:
    return ((imm & 0xFFF) << 20) | (rs1 << 15) | (rd << 7) | 0x13


def lui(rd: int, upper20: int) -> int:
    return ((upper20 & 0xFFFFF) << 12) | (rd << 7) | 0x37


def sw(rs2: int, rs1: int, imm: int = 0) -> int:
    imm &= 0xFFF
    return ((imm >> 5) << 25) | (rs2 << 20) | (rs1 << 15) | (2 << 12) | ((imm & 31) << 7) | 0x23


def program(kind: str, count: int) -> tuple[bytes, list[int], list[int]]:
    insns: list[int]
    expected: list[int]
    if kind == "independent":
        insns = [addi(i % 31 + 1, 0, i % 2047 + 1) for i in range(count)]
        expected = [i % 2047 + 1 for i in range(count)]
    elif kind == "dependent":
        insns = [addi(1, 1, 1) for _ in range(count)]
        expected = list(range(1, count + 1))
    else:
        raise ValueError(kind)
    insns += [lui(31, 0x80040), addi(1, 0, 1), sw(1, 31)]
    return struct.pack("<" + "I" * len(insns), *insns), insns, expected


def parse_stats(path: Path) -> dict[str, int]:
    text = path.read_text()
    matches = re.findall(r"(\w+)=(-?\d+)", text)
    return {key: int(value) for key, value in matches}


def run_case(sim: Path, name: str, kind: str, count: int, out: Path,
             max_cycles: int):
    binary, expected_insns, expected_values = program(kind, count)
    bin_path = out / f"{name}.{kind}.{count}.bin"
    log_path = out / f"{name}.{kind}.{count}.log"
    exec_path = out / f"{name}.{kind}.{count}.execution"
    bin_path.write_bytes(binary)
    cmd = [str(sim), "--bin", str(bin_path), "--tohost", hex(TOHOST),
           "--max-cycles", str(max_cycles), "--log", str(log_path),
           "--execution", str(exec_path)]
    result = subprocess.run(cmd, capture_output=True, check=True)
    if len(result.stdout) % 28:
        raise RuntimeError(f"{name}/{kind}/{count}: malformed retirement stream ({len(result.stdout)} bytes)")
    records = [struct.unpack_from("<7I", result.stdout, offset)
               for offset in range(0, len(result.stdout), 28)]
    if len(records) != len(expected_insns):
        raise AssertionError(f"{name}/{kind}/{count}: retired {len(records)}, expected {len(expected_insns)}")
    for i, (record, insn) in enumerate(zip(records, expected_insns)):
        pc, actual, rd, data, addr, mask, wdata = record
        if pc != BASE + 4 * i or actual != insn:
            raise AssertionError(f"{name}/{kind}/{count}: record {i} has pc/inst {pc:#x}/{actual:#x}")
        if i < count:
            want_rd = (i % 31 + 1) if kind == "independent" else 1
            want_data = expected_values[i]
            if (rd, data, addr, mask, wdata) != (want_rd, want_data, 0, 0, 0):
                raise AssertionError(f"{name}/{kind}/{count}: bad data record {i}: {record}")
    final = records[-1]
    if final[2:] != (0, 0, TOHOST, 15, 1):
        raise AssertionError(f"{name}/{kind}/{count}: bad stop store record {final}")
    stats = parse_stats(log_path)
    if stats.get("retired") != len(expected_insns) or stats.get("result") != 1:
        raise AssertionError(f"{name}/{kind}/{count}: incorrect simulator summary {stats}")
    if records[-3][2:] != (31, TOHOST, 0, 0, 0) or records[-2][2:] != (1, 1, 0, 0, 0):
        raise AssertionError("mailbox setup mismatch")
    return stats, sha256(binary).hexdigest(), sha256(result.stdout).hexdigest(), exec_path


def execution_summary(path, stats):
    # Keep every cycle. Dropping the zeros makes D7 look four-wide.
    widths = []
    with path.open() as f:
        for row in csv.DictReader(f, delimiter=" "):
            if int(row["cycle"]) != len(widths) + 1:
                raise AssertionError(f"nonconsecutive trace in {path}")
            widths.append(len([pc for pc in row["retire_pcs"].split(",") if pc and pc != "-"]))
    for i in range(5):
        if stats[f"group{i}"] != widths.count(i):
            raise AssertionError(f"cycle counters disagree with {path}")
    return max((len(list(g)) for n, g in groupby(widths) if n == 4), default=0)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--build", type=Path, default=Path(__file__).resolve().parents[1] / "build")
    parser.add_argument("--out", type=Path, required=True)
    args = parser.parse_args()
    args.out.mkdir(parents=True, exist_ok=True)
    runs, traces = [], {}
    fields = "retired cycles group0 group1 group2 group3 group4 robFull prfFull issued"
    for core in ("drain", "stream", "sustained"):
        sim = args.build / f"{core}_sim"
        cycles = {}
        for count in (4096, 32768, 64):
            kind = "dependent" if count == 64 else "independent"
            stats, image, digest, execution = run_case(sim, core, kind, count, args.out, 200000)
            if digest != traces.setdefault(count, digest):
                raise AssertionError(f"{core}/{count}: retirement differs from D7")
            longest = execution_summary(execution, stats)
            if core == "sustained" and kind == "independent" and longest * 4 != count:
                raise AssertionError(f"{count}: broken four-wide streak ({longest})")
            cycles[count] = stats["cycles"]
            runs.append(dict(core=core, kind=kind, count=count, longest4=longest,
                             image_sha256=image, trace_sha256=digest,
                             **{k: stats[k] for k in fields.split()}))
            print(core, kind, count, cycles[count], "cycles, longest streak", longest)
        delta = cycles[32768] - cycles[4096]
        print(f"{core}: {(32768 - 4096) / delta:.6f} ADDIs/cycle")
        if {"drain": 14336, "sustained": 7168}.get(core, delta) != delta:
            raise AssertionError("unexpected incremental cycle count")
    with (args.out / "controls.csv").open("w", newline="") as f:
        writer = csv.DictWriter(f, fieldnames=runs[0], lineterminator="\n")
        writer.writeheader()
        writer.writerows(runs)


if __name__ == "__main__":
    main()
