"""D7 call fusion. Reconcile linked images, complete retirements and clocked paths."""
import argparse
from collections import Counter
import csv
from hashlib import sha256
import json
import os
from pathlib import Path
import re
import sys

from check_calls import compare

ROOT = Path(__file__).resolve().parents[3]
sys.path.insert(0, str(ROOT / "physical_design/asap7"))
from report import areas, require, row

# Digest of the sorted input-RTL checksums. Preserve the historical D7 setup.
RTL = {
    "drain": "32d11c9175b562cf905c74af4c0aebe39b6d4fc930e64c5f4619980e46f0a1d0",
    "fusion": "8aef8dfabd37fb6f4ff0227a61f93bd2fe5bcb10e37eaeec670c624266d39d0a",
    "fusion2": "1ab1b8a127fa2149fa8fc50a5c06c7cfbb15dc42d12749da69c8118ee1450297",
}


def read_csv(path):
    with path.open() as f:
        return list(csv.DictReader(f))


def write(path, data):
    with path.open("w", newline="") as f:
        w = csv.DictWriter(f, fieldnames=data[0], lineterminator="\n")
        w.writeheader()
        w.writerows(data)


def physical(core, args, area, rtl_hashes=RTL, outputs=747):
    d = args.mapped / core
    rtl = sorted((d / "rtl.sha256").read_text().splitlines(), key=lambda s: s.split()[1])
    require(sha256(("\n".join(rtl)+"\n").encode()).hexdigest() == rtl_hashes[core], f"{core} RTL")
    for line in rtl:
        digest, file = line.split()
        require(sha256((args.generated / core / file).read_bytes()).hexdigest() == digest, file)
    net = sha256((d / "netlist.v").read_bytes()).hexdigest()
    require(net == (d / "netlist.sha256").read_text().split()[0], f"{core} netlist")
    sta = (d / "sta.log").read_text()
    require(" time 1ps" in sta and " capacitance 1fF" in sta and
            f"168 data_inputs {outputs} outputs" in sta, f"{core} STA units or ports")
    commands = Counter(line.split(" [")[0] for line in (d / "constraints.sdc").read_text().splitlines()
                       if line and not line.startswith(("#", "current_design ")))
    require(commands == {"create_clock -name clk -period 1000.0000": 1,
                         "set_input_delay 0.0000 -clock": 168, "set_input_transition 50.0000": 168,
                         "set_output_delay 0.0000 -clock": outputs, "set_load -pin_load 2.0000": outputs},
            f"{core} different SDC")
    timing = row(d, area, {})
    stages = read_csv(args.budgets / core / "budget.csv")
    critical = max(stages, key=lambda r: float(r["period_ps"]))
    require(sum(int(r["registers"]) for r in stages) == timing["flops"] and
            float(critical["period_ps"]) == timing["r2r"] and
            (args.budgets / core / "r2r.rpt").read_bytes() == (d / "r2r.rpt").read_bytes(),
            f"{core} budget coverage")
    fields = "cells flops um2 r2r r2r_from r2r_to overall overall_from overall_to hold electrical"
    out = dict(core=core, rtl_sha256=rtl_hashes[core], netlist_sha256=net,
               **{k: timing[k] for k in fields.split()})
    return out, [dict(core=core, **r) for r in stages]


def metrics(r, timing, field="fusedCalls"):
    t, n = r["cycles"], r["retired"]
    require(t > 0 and 0 < r["fetchEdges"] <= t and 0 < r["issued"] <= 4*t and
            n == r["macros"] + r[field] and 0 <= 2*r[field] <= n,
            "Inconsistent counts")
    return dict(ipc=f"{n/t:.9f}", macro_ipc=f"{r['macros']/t:.9f}",
                slot_fraction=f"{r['issued']/(4*t):.9f}", fetch_fraction=f"{r['fetchEdges']/t:.9f}",
                r2r_us=f"{t*timing['r2r']/1e6:.9f}", all_us=f"{t*timing['overall']/1e6:.9f}")


def main():
    ap = argparse.ArgumentParser(description=__doc__)
    for k in ("census", "calls", "mapped", "budgets", "liberty", "lef", "out"):
        ap.add_argument("--" + k, type=Path, required=True)
    ap.add_argument("--generated", type=Path, default=ROOT / "rtl/DeepNyte/rv32i/generated")
    ap.add_argument("--study", type=Path, default=ROOT / "tests/sim/build/study")
    args = ap.parse_args()
    load = lambda name: json.loads((args.study / (name + ".json")).read_text())
    manifest, widths, control = load("manifest"), load("measurements"), load("drain")
    raw = read_csv(args.census)
    census = {r["name"]: r for r in raw}
    require(len(raw) == len(manifest) == 22 and manifest.keys() == census.keys() == widths.keys()
            and sum(r["retired"] for r in manifest.values()) == 236802283, "Bad suite")
    area = areas(args.liberty, args.lef)
    timing, stages, work = {}, [], []
    for core in RTL:
        timing[core], families = physical(core, args, area)
        stages.extend(families)
        runs = load(core)
        # A new binary with calls needs its own cohort. This particular linked
        # suite has none, so require exact cycle and speculative-counter equality.
        require(runs.keys() == manifest.keys() and runs == control, f"{core} differs on no-pair input")
        for name, r in sorted(runs.items()):
            m, counted, ref = manifest[name], census[name], widths[name]["1"]
            image = (Path(os.environ["BOOK"]) / "src/test/resources/benchmark"
                     if name == "rv32i_bench" else args.study) / (name + ".bin")
            require(sha256(image.read_bytes()).hexdigest() == m["sha256"], f"{name} image")
            require(not any(int(counted[k]) for k in "staticLui staticAuipc staticFar lui auipc far".split())
                    and r["fusedCalls"] == 0, f"{name} changed eligibility")
            require(r["trace"] == counted["trace"] == ref["trace"] and
                    r["retired"] == int(counted["retired"]) == m["retired"] == ref["retired"] and
                    r["result"] == m["expected"] == ref["result"] and
                    int(counted["jalr"]) + int(counted["jalLink"]) <= r["jumps"], name)
            log = args.study / f"{name}.{core}_sim.log"
            stats = {k: int(v) for k, v in (x.split("=") for x in log.read_text().split())}
            require(dict(stats, trace=r["trace"]) == r, f"{name} stale log")
            fields = "cycles retired macros fusedCalls fetchEdges issued redirects allocations result trace"
            work.append(dict(name=name, core=core, image_sha256=m["sha256"],
                             **{k: r[k] for k in fields.split()}, **metrics(r, timing[core])))
    calls = compare(args.calls)
    for r in calls:
        r.update(metrics(r, timing[r["core"]]))
    args.out.mkdir(parents=True, exist_ok=True)
    for name, data in [("census", raw), ("suite", work), ("controls", calls),
                       ("timing", list(timing.values())), ("stages", stages)]:
        write(args.out / f"{name}.csv", data)
        print(name, len(data))


if __name__ == "__main__":
    main()
