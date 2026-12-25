"""Recover all five grant and retirement bins without re-running full workloads."""
import argparse
from collections import Counter
import csv
from itertools import groupby
from pathlib import Path
import subprocess

from build import require, sha
from products import BASE, program
from summary import write


def table(path, delimiter=","):
    with path.open() as f:
        yield from csv.DictReader(f, delimiter=delimiter)


def aggregate(name, scope, dataset, source, window, rows):
    lo, hi = window
    require(0 < lo <= hi, name)
    values = [rows.get(t, 0) for t in range(lo, hi+1)]
    counts = Counter(values)
    require(min(values) >= 0 and max(values) <= 4, counts)
    peak = max(sum(1 for _ in g) if x == 4 else 0 for x, g in groupby(values))
    return dict(design=dataset, name=name, scope=scope, event=source, first=lo, last=hi,
                clocks=len(values), count=sum(values), rate=sum(values)/len(values),
                longest_four=peak, **{f"width{j}": counts[j] for j in range(5)})


def micro(d, design, sample):
    name = sample["name"]
    folder = d / name
    image, start, end, _ = program(name)
    require(image == (folder / "code.bin").read_bytes(), name)
    retired, grants, products = Counter(), Counter(), Counter()
    for row in table(folder/"retirements", " "):
        if start <= int(row["pc"], 16) < end:
            retired[int(row["cycle"])] += 1
    for row in table(folder/"grant.txt", " "):
        for pc in row["issue_pcs"].split(","):
            if pc == "-" or not start <= int(pc, 16) < end:
                continue
            t = int(row["cycle"])
            grants[t] += 1
            offset = int(pc, 16) - BASE
            if int.from_bytes(image[offset:offset+4], "little") >> 25 == 1:
                products[t] += 1
    for event, hist in [("grant", grants), ("multiply", products), ("retire", retired)]:
        rec = aggregate(name, "kernel PC span", design, event, (min(hist), max(hist)), hist)
        require(rec["count"] == int(sample["products" if event=="multiply" else "kernel_retired"]), name)
        if event == "multiply":
            require(all(rec[f"width{i}"] == int(sample[f"grant{i}"]) for i in range(5)), name)
        if event == "retire":
            require(rec["clocks"] == int(sample["retirement_span"]), name)
        yield rec


def fir(root, design, sim, r, out):
    folder = root / r["opt"] / "fir/z"
    rec = out / (design+"-"+r["opt"])
    rec.mkdir(exist_ok=True)
    # Only the small FIR is replayed if its issue trace was not retained.
    exe = folder / "issue"
    if not exe.exists():
        exe = rec/"execution"
        raw = rec/"retire.raw"
        if not exe.exists():
            with raw.open("wb") as f:
                subprocess.run([sim, "--bin", folder/"code.bin", "--tohost", r["tohost"],
                                "--max-cycles", r["limit"], "--execution", exe, "--log", rec/"log"],
                               stdout=f, check=True)
        require(sha(raw) == r["trace_sha256"], "FIR replay")
    require(sha(folder/"code.bin") == r["sha256"], "input")
    rows = list(table(exe, " "))
    require(len(rows)==int(r["cycles"]) and all(int(row["cycle"])==i
            for i, row in enumerate(rows, 1)), "FIR cycles missing or out of order")
    grants = {int(x["cycle"]): int(x["issue_mask"]).bit_count() for x in rows}
    retired = {int(x["cycle"]): x["retire_pcs"].count(",") for x in rows}
    require(sum(grants.values()) == int(r["issued"]) and sum(retired.values()) == int(r["retired"]), r)
    for what, values in [("grant", grants), ("retire", retired)]:
        for kernel in (True, False):
            lo = int(r["kernel_start_exclusive"])+1 if kernel else 1
            hi = int(r["kernel_end"]) if kernel else len(rows)
            scope = "kernel retirement interval" if kernel else "program"
            row = aggregate("fir-"+r["opt"], scope, design, what, (lo, hi), values)
            if kernel and what == "retire":
                require(row["count"] == int(r["kernel_retired"]), row)
            yield row


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("out", type=Path)
    p.add_argument("--case", nargs=4, metavar=("LABEL", "PRODUCTS", "RUNS", "SIM"),
                   action="append", required=True)
    args = p.parse_args()
    args.out.mkdir(parents=True, exist_ok=True)
    samples = []
    for design, products, root, sim in args.case:
        products, root, sim = map(Path, (products, root, sim))
        for r in table(products/"products.csv"):
            samples.extend(micro(products, design, r))
        for r in table(root / ("complete-programs.csv" if design == "one" else "pilot.csv")):
            if r["name"]=="fir" and r["isa"]=="rv32i_zmmul":
                samples.extend(fir(root, design, sim, r, args.out))
    require(len(samples) == 26 * len(args.case), "missing cadence measurements")
    write(args.out/"cadence.csv", samples)


if __name__ == "__main__":
    main()
