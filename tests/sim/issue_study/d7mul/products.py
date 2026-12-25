"""Measure shared and per-lane product rate, recurrence and two 1024-output FIR schedules."""
import argparse
from collections import Counter
import csv
from itertools import groupby
from pathlib import Path
import re
import struct
import subprocess
import sys

from build import reference, require, sha

sys.path.insert(0, str(Path(__file__).resolve().parents[3] / "riscof"))
from issue_trace import verify  # noqa: E402


BASE, HOST = 0x80000000, 0x80040000
CASES = ["mul", "halves", "recurrence", "mul-add", "fir-sliding", "fir-taps"]


def program(name):
    words, expected = [], {}

    def pc():
        return BASE + 4 * len(words)

    def init(d, val):
        words.append(((val & 4095) << 20) | d << 7 | 19)

    def op(d, a, b, mul=True, fn=0):
        words.append((int(mul) << 25) | b << 20 | a << 15 | fn << 12 | d << 7 | 51)

    if name.startswith("fir"):
        xs = [3 + 5*(i % 11) for i in range(1027)]
        for i, sample in enumerate(xs[:11]):
            init(3+i, sample)
        for i, coeff in enumerate([2, -1, 3, -2]):
            init(14+i, coeff)
        init(0, 0)
        start = pc()

        def product(d, k, i):
            op(d, 3+((i+3-k) % 11), 14+k)

        def check_output(i):
            y = 2*xs[i+3] - xs[i+2] + 3*xs[i+1] - 2*xs[i]
            expected[pc()] = y & 0xffffffff

        if name == "fir-sliding":
            # Four products per output and a dependent three-add reduction.
            for i in range(1024):
                for k in range(4):
                    product(18+k, k, i)
                op(22, 18, 19, False)
                op(22, 22, 20, False)
                check_output(i)
                op(22, 22, 21, False)
        else:
            # Four adjacent outputs at once with separate accumulators.
            for i in range(0, 1024, 4):
                for j in range(4):
                    product(18+j, 0, i+j)
                for k in range(1, 4):
                    for j in range(4):
                        product(26+j, k, i+j)
                    for j in range(4):
                        if k == 3:
                            check_output(i+j)
                        op(18+j, 18+j, 26+j, False)
    else:
        init(1, -127)
        init(2, -3)
        init(3, 7)
        init(0, 0)
        start = pc()
        for i in range(4096):
            if name in ("mul", "halves"):
                op(8+i % 16, 1, 2, fn=i % 4 if name == "halves" else 0)
            else:
                op(3, 3, 2, name == "recurrence" or i % 2 == 0)
    end = pc()
    words.append(0x80040fb7)  # LUI x31,0x80040
    init(30, 1)
    words.extend([0x01efa023, 0x0000006f])  # SW x30,0(x31) and halt loop
    return struct.pack("<%dI" % len(words), *words), start, end, expected


def longest(values, peak):
    return max(sum(1 for _ in run) if n == peak else 0 for n, run in groupby(values))


def measure(name, args):
    d = args.out / name
    d.mkdir(parents=True, exist_ok=True)
    blob, start, end, expected = program(name)
    img = d / "code.bin"
    img.write_bytes(blob)
    count = reference(d, "z", HOST, 1)
    require(count == (end-BASE)//4 + 3, "exit count")
    raw, trace, execution = d / "rtl.raw", d / "retirements", d / "grant.txt"
    with raw.open("wb") as f:
        subprocess.run([args.sim, "--bin", img, "--tohost", str(HOST), "--log", d / "log",
                        "--trace", trace, "--execution", execution], stdout=f, check=True)
    n = int(subprocess.check_output([args.checker, img, raw, str(HOST), "1", "z", d / "counts"]))
    log = d / "spike.trace"
    with (d / "spike-check.txt").open("w") as f:
        subprocess.run(["spike", "--isa=rv32i_zmmul_zicclsm", "-m0x80000000:0x400000",
                        "--log-commits", "--log=" + str(log), "-d",
                        "--debug-cmd=" + str(d / "spike.cmd"), d / "spike.elf"],
                       stdout=f, stderr=f, check=True, timeout=60)
    require(n == count == verify(trace, log, HOST), name)
    stats = dict(re.findall(r"(\w+)=(\d+)", (d / "log").read_text()))
    require(int(stats["retired"]) == count and stats["result"] == "1", name)
    retired, grants, mult = {}, {}, Counter()
    with trace.open() as f:
        next(f)
        for row in f:
            cycle, _, pc, _, _, value = row.split()
            pc = int(pc, 16)
            if pc in expected:
                require(int(value, 16) == expected[pc], (pc, value))
            if start <= pc < end:
                require(pc not in retired, row)
                retired[pc] = int(cycle)
    with execution.open() as f:
        for row in csv.DictReader(f, delimiter=" "):
            for entry in row["issue_pcs"].split(","):
                if entry == "-":
                    continue
                pc = int(entry, 16)
                if start <= pc < end:
                    require(pc not in grants, row)
                    grants[pc] = t = int(row["cycle"])
                    word, = struct.unpack_from("<I", blob, pc-BASE)
                    if word >> 25 == 1:
                        mult[t] += 1
    require(set(grants) == set(retired) == set(range(start, end, 4)), name)
    require(all(grants[p] < retired[p] for p in grants), name)
    if name.startswith("fir"):
        require(len(expected) == 1024 and sum(mult.values()) == 4096, name)
    first, last = min(mult), max(mult)
    values = [mult[t] for t in range(first, last+1)]
    peak = max(values)
    require(peak <= args.units, peak)
    widths = Counter(values)
    gap = ""
    if name in ("recurrence", "mul-add"):
        intervals = Counter(grants[p] - grants[p-4] for p in range(start+4, end, 4))
        # An adjacent dependent ADD can share its producer's selection.
        paired = name == "mul-add" and int(stats.get("linkedRetired", 0))
        require(min(intervals) >= (0 if paired else 1), intervals)
        require(intervals.get(0, 0) == (paired or 0), "simultaneous linked grants")
        gap = " ".join("%d*%d" % x for x in sorted(intervals.items()))
    elapsed = max(retired.values()) - min(retired.values()) + 1
    return dict(name=name, units=args.units, program_retired=count, cycles=int(stats["cycles"]),
                kernel_retired=len(retired), retirement_span=elapsed, span_ipc=len(retired)/elapsed,
                products=sum(mult.values()), grant_span=len(values), grant_rate=sum(mult.values())/len(values),
                peak=peak, longest_peak_run=longest(values, peak), checked_outputs=len(expected),
                adjacent_grant_gaps=gap, **{"grant"+str(i): widths[i] for i in range(5)},
                image_sha256=sha(img), trace_sha256=sha(raw))


def main():
    p = argparse.ArgumentParser(description=__doc__)
    for key in ("sim", "checker", "out"):
        p.add_argument(key, type=Path)
    p.add_argument("--units", type=int, choices=(1, 4), default=1)
    args = p.parse_args()
    results = [measure(name, args) for name in CASES]
    if args.units == 1:
        for r in results[:2]:
            require(r["longest_peak_run"] == r["products"] == 4096 and r["peak"] == 1, r)
        for r in results[2:4]:
            require(r["adjacent_grant_gaps"] == "4*4095", r)
    with (args.out / "products.csv").open("w") as f:
        w = csv.DictWriter(f, fieldnames=results[0], lineterminator="\n")
        w.writeheader()
        w.writerows(results)


if __name__ == "__main__":
    main()
