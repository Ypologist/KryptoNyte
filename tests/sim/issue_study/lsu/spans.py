"""Spans include the first and last event. Adjacent grant gaps exclude fill."""
from collections import Counter
from pathlib import Path
import csv
import os
import subprocess
import sys

base = Path(sys.argv[1]) / "sustained_lsu"
nm = os.environ.get("RISCV_TOOLCHAIN_PREFIX", "riscv64-unknown-elf-") + "nm"
symbols = {v[2]: int(v[0], 16) for v in
           map(str.split, subprocess.check_output([nm, base.with_suffix(".elf")], text=True).splitlines())
           if len(v) == 3}
cases = ["independent_loads", "dependent_loads", "load_use", "independent_alu"]
rows = []
for core in sys.argv[2:]:
    for wait in (0, 6, 19):
        prefix = f"{base}.{core}.{wait}"
        issue, retire = {}, {}
        with open(prefix+".exec") as f:
            header = next(f).split()
            last = {}
            canceled = Counter()
            for line in f:
                v = line.split()
                if "retry_previous" in header:
                    mask = int(v[header.index("retry_previous")])
                    for bank in range(4):
                        if mask >> bank & 1:
                            pc = last[bank]
                            if issue[pc].pop() != int(v[0]) - 1:
                                raise ValueError("RR veto without a matching grant")
                            canceled[pc] += 1
                    last = {i: int(x,16) for i,x in enumerate(v[4].split(',')) if x != '-'}
                for log, field in [(issue, 4), (retire, 11)]:
                    for pc in v[field].strip(",").split(","):
                        if pc != "-":
                            log.setdefault(int(pc, 16), []).append(int(v[0]))
        for name in cases:
            pcs = list(range(symbols[name+"_begin"], symbols[name+"_end"], 4))
            if not all(len(issue[pc]) == len(retire[pc]) == 1 for pc in pcs):
                raise ValueError(f"duplicate grant/retirement in {name}")
            grants = [issue[pc][0] for pc in pcs]
            commits = [retire[pc][0] for pc in pcs]
            span = max(commits)-min(commits)+1
            ic = max(grants)-min(grants)+1
            if name == "load_use":
                gaps = [b-a for a, b in zip(grants[::2], grants[1::2])]
            elif name == "dependent_loads":
                gaps = [b-a for a, b in zip(grants, grants[1:])]
            else:
                gaps = []
            dist = " ".join(f"{g}x{n}" for g,n in sorted(Counter(gaps).items()))
            row = dict(core=core, wait=wait, region=name, instructions=len(pcs),
                       grant_span=ic, retire_span=span, gaps=dist)
            if "retry_previous" in header:
                print("extra reservations canceled in RR", sum(canceled[pc] for pc in pcs))
            print(row)
            rows.append(row)
with (base.parent / "micro.csv").open("w") as f:
    w = csv.DictWriter(f, list(rows[0]), lineterminator="\n")
    w.writeheader()
    w.writerows(rows)
