"""Account for each packed load after the caller has compared its complete Spike trace."""
import csv
from collections import Counter, defaultdict
import os
from pathlib import Path
import subprocess
import sys


def check(test, reason):
    if not test:
        raise ValueError(reason)


def words(row):
    return [int(x, 16) for x in row.strip(",").split(",") if x != "-"]


def analyze(base, core, wait, symbols, load_pcs):
    with open(f"{base}.{core}.{wait}.exec") as file:
        trace = {int(r["cycle"]): r for r in csv.DictReader(file, delimiter=" ")}
    grants = defaultdict(list)
    retire = defaultdict(list)
    for clock, row in trace.items():
        for pc in words(row["issue_pcs"]):
            grants[pc].append(clock)
        for pc in words(row["retire_pcs"]):
            retire[pc].append(clock)
    for name in ("integer", "even", "striped", "cluster"):
        pcs = range(symbols[name + "_begin"], symbols[name + "_end"],
                    8 if name == "cluster" else 4)
        check(len(pcs) == 128 and all(len(grants[p]) == len(retire[p]) == 1 for p in pcs),
              f"lost or repeated grant or retirement in {name}")
        ticks = [grants[p][0] for p in pcs]
        commits = [retire[p][0] for p in pcs]
        counts = Counter(ticks)
        accepted = denied = excess = 0
        retries = set()
        if name == "integer":
            gaps = [b - a for a, b in zip(ticks, ticks[1:])]
            if core in ("knot64",):
                check(set(gaps) == {0, 1} and max(counts.values()) == 2,
                      "dependent bypass needs same-edge pairs and one-edge links")
            else:
                check(set(gaps) == {1}, "integer recurrence")
        else:
            for clock in counts:
                # The four grant lanes are ordered by port arbitration priority.
                # Even a later load outside the ROI can win the first port.
                loads = [p for p in words(trace[clock]["issue_pcs"]) if p in load_pcs]
                if core != "ribbon64":
                    check(len(loads) <= 2, f"overbooked reads at {clock}")
                beat = trace[clock+2]
                for lane, pc in enumerate(loads):
                    if pc not in pcs:
                        continue
                    if lane < 2:
                        state = int(beat[("secondary", "primary")[lane]])
                        check(state & 16, f"missing private offer {pc:x}")
                        if state & 1:
                            accepted += 1
                            continue
                        denied += 1
                    else:
                        excess += 1
                    end = retire[pc][0]
                    check(end > clock+1 and end not in retries and trace[end]["mem"] == "ack"
                          and trace[end]["ordered_store"] == "0", f"missing demand retry {pc:x}")
                    retries.add(end)
            check(accepted + denied + excess == 128, "read accounting")
            if wait == 0 and base.name == "isolated" and core != "ribbon64":
                # An instruction stream may enter partway through a group.
                # Count both boundary clocks. Every interior edge must be full.
                shape = [counts[t] for t in range(min(ticks), max(ticks)+1)]
                check(accepted == 128 and shape in ([2]*64, [1]+[2]*63+[1]),
                      f"{core}: issue or port gap in {name}: {shape}")
        yield dict(core=core, wait=wait, region=name, count=len(pcs),
                   grant_span=max(ticks)-min(ticks)+1, retire_span=max(commits)-min(commits)+1,
                   max_grants=max(counts.values()), dual=sum(v == 2 for v in counts.values()),
                   accepted=accepted, denied=denied, excess=excess, retries=len(retries))


if __name__ == "__main__":
    base = Path(sys.argv[1])
    nm = os.environ.get("RISCV_TOOLCHAIN_PREFIX", "riscv64-unknown-elf-") + "nm"
    lines = subprocess.check_output([nm, base.with_suffix(".elf")], text=True).splitlines()
    symbols = {r[2]: int(r[0], 16) for r in map(str.split, lines) if len(r) == 3}
    dis = os.environ.get("RISCV_TOOLCHAIN_PREFIX", "riscv64-unknown-elf-") + "objdump"
    dump = subprocess.check_output([dis, "-d", base.with_suffix(".elf")], text=True)
    load_pcs = {int(row[0].rstrip(":"), 16) for row in map(str.split, dump.splitlines())
                if len(row) > 2 and row[0].endswith(":") and len(row[1]) == 8
                and all(x in "0123456789abcdef" for x in row[1]) and int(row[1], 16) & 127 == 3}
    rows = [row for core in sys.argv[2:] for wait in (0, 6, 19)
            for row in analyze(base, core, wait, symbols, load_pcs)]
    with base.with_suffix(".csv").open("w") as out:
        writer = csv.DictWriter(out, list(rows[0]), lineterminator="\n")
        writer.writeheader()
        writer.writerows(rows)
