"""Probe the same Verilated archives, retaining a cycle count for every bin."""
import argparse
from collections import Counter
import csv
import itertools
from pathlib import Path
import subprocess

from build import require, sha
from flow_report import counters
from products import HOST, program, CASES
from summary import write

SIZES = {"mulflow": 32, "flow64": 64, "muladd": 32, "pair64": 64}


def read(path, sep=","):
    with path.open() as f:
        yield from csv.DictReader(f, delimiter=sep)


def record(probe, root, name, out):
    if name in CASES:
        d = root / "products" / name
        host, limit, log = HOST, 1000000, d / "log"
    else:
        d = root / "z" / name[-2:] / "fir" / "z"
        log = d / "rtl.log"
        spec = next(r for r in read(root / "z/pilot.csv")
                    if r["name"] == "fir" and r["opt"] == name[-2:])
        host, limit = spec["tohost"], spec["limit"]
    out.mkdir(parents=True, exist_ok=True)
    raw, trace, events = out / "stream.raw", out / "retirements", out / "execution"
    with raw.open("wb") as f:
        subprocess.run([probe, "--bin", d/"code.bin", "--tohost", str(host), "--max-cycles",
                        str(limit), "--execution", events, "--log", out/"rtl.log",
                        "--trace", trace], stdout=f, check=True)
    require(sha(raw) == sha(d / "rtl.raw") and sha(trace) == sha(d/"retirements"), name)
    require(counters(out/"rtl.log") == counters(log), name)


def sample(design, name, root, out):
    entries = SIZES[design]
    stats = counters(out / "rtl.log")
    paired = design in ("muladd", "pair64")
    require(all((k in stats)==paired for k in ("linkedGrants", "linkedRetired")), design)
    data = root/"products"/name if name in CASES else root/"z"/name[-2:]/"fir/z"
    expected = next(r for r in read(root/"products/products.csv") if r["name"] == name) \
        if name in CASES else next(r for r in read(root/"z/pilot.csv")
                                  if r["name"] == "fir" and r["opt"] == name[-2:])
    require(sha(out/"stream.raw") == expected["trace_sha256"] == sha(data/"rtl.raw"), name)
    require(sha(out/"retirements") == sha(data/"retirements"), name)
    log = "log" if name in CASES else "rtl.log"
    require(stats == counters(data/log), name)
    require(sha(data/"code.bin") == expected.get("sha256", expected.get("image_sha256")), name)
    if name in CASES:
        image, first, end, _ = program(name)
        require(image == (data/"code.bin").read_bytes(), name)
        span = [int(r["cycle"]) for r in read(out/"retirements", " ")
                if first <= int(r["pc"], 16) < end]
        lo, hi = min(span), max(span)
        require(hi-lo+1 == int(expected["retirement_span"]), name)
    else:
        lo, hi = int(expected["kernel_start_exclusive"])+1, int(expected["kernel_end"])
        require(hi-lo+1 == int(expected["kernel_cycles"]), name)
    # Always gate by cycle, not by a selected PC. Count speculative and
    # harness grants in the interval. The separate cadence file gates by PC.
    state = {"program": Counter(), "retire_interval": Counter()}
    hist = {scope: Counter() for scope in state}
    retire = itertools.groupby(read(out / "retirements", " "), key=lambda r: int(r["cycle"]))
    groups = iter((c, [int(x["pc"], 16) for x in group]) for c, group in retire)
    next_group = next(groups, None)
    for t, r in enumerate(read(out / "execution", " "), 1):
        require(None not in r and int(r["cycle"]) == t, (name, t))
        pcs = [int(pc, 16) for pc in r.pop("retire_pcs").split(",") if pc and pc != "-"]
        grants = r.pop("issue_pcs").split(",")
        mem = r.pop("mem")
        v = {k: int(x) for k, x in r.items()}
        mask = sum((g != "-") << i for i, g in enumerate(grants))
        require(len(grants)==4 and mask==v["issue_mask"], t)
        require(all(v[k] in (0,1) for k in ("rob_block","prf_block","cleanup")) and
                (v["rob_block"] == 0 or v["rows"] == entries//4), t)
        require(0 <= v["banks"] <= v["eligible"] <= v["awake"] <= v["pending"]
                <= v["rows"]*4 <= entries and 0 <= v["free_names"] <= entries+16, t)
        require(mask.bit_count() == v["banks"] + v["joined"] and
                0 <= v["joined"] <= 2 and 0 <= v["linked"] <= len(pcs)//2, t)
        if pcs:
            require((t, pcs) == next_group, (name,t,pcs,next_group))
            next_group = next(groups, None)
        values = dict(issue=mask.bit_count(), retire=len(pcs), occupancy=v["rows"],
                      pending=v["pending"], free=v["free_names"], awake=v["awake"],
                      eligible=v["eligible"], banks=v["banks"], rob_block=v["rob_block"],
                      prf_block=v["prf_block"], joined=v["joined"], linked=v["linked"])
        for scope, c in state.items():
            if scope != "program" and not lo <= t <= hi:
                continue
            hist[scope].update(values.items())
            c.update(values)
            c["clocks"] += 1
            if scope == "program":
                # Each committed pair needs a previous grant. Its grant
                # may be outside a shorter observation interval.
                require(c["joined"] >= c["linked"], (name, t))
            c["occupied_full"] += int(v["rows"] == entries//4)
            c["pending_no_issue"] += int(v["pending"] > 0 and mask == 0)
            c["no_eligible"] += int(v["eligible"] == 0 and not v["cleanup"])
            c["cleanup"] += v["cleanup"]
            c["memory_ack"] += int(mem=="ack")
            c["memory_wait"] += int(mem=="wait")
            c["wb_restricted_slots"] += min(4, v["awake"]) - min(4, v["eligible"])
            c["bank_gap_slots"] += min(4, v["eligible"]) - v["banks"]
    require(t == stats["cycles"] and next_group is None, name)
    s = state["program"]
    for k, v in dict(clocks="cycles", retire="retired", issue="issued", occupancy="occupiedRows",
                     pending="pending", rob_block="robFull", prf_block="prfFull",
                     joined="linkedGrants", linked="linkedRetired").items():
        require(s[k] == (stats[v] if paired or not v.startswith("linked") else 0),
                (design, name, k))
    for i in range(5):
        require(hist["program"]["retire", i] == stats[f"group{i}"], name)
    require(state["retire_interval"]["retire"] == int(expected["kernel_retired"]), name)
    for scope, c in state.items():
        label = dict(design=design, name=name, scope=scope, first=lo if scope!="program" else 1,
                     last=hi if scope!="program" else t)
        require(c["clocks"] == label["last"]-label["first"]+1, label)
        h = hist[scope]
        rows = []
        for event in values:
            bins = {n: k for (e,n), k in h.items() if e==event}
            require(sum(bins.values()) == c["clocks"] and
                    sum(n*k for n,k in bins.items()) == c[event], (label,event))
            for n, count in sorted(bins.items()):
                rows.append(dict(**label, event=event, bin=n, clocks=count))
        yield dict(**label, **c, min_free=min(n for e,n in h if e=="free"),
                   max_pending=max(n for e,n in h if e=="pending")), rows


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("out", type=Path)
    p.add_argument("--case", nargs=2, action="append", required=True, metavar=("CORE","TRIAL"))
    p.add_argument("--check", action="store_true", help="re-read already captured logs")
    args = p.parse_args()
    totals, bins = [], []
    require(sorted(c[0] for c in args.case)==sorted(SIZES), "need all four cases")
    for design, trial in args.case:
        base = args.out/design
        for name in CASES+["fir-o1","fir-o3"]:
            if not args.check:
                record(base/"observer", Path(trial), name, base/name)
            for summary, rows in sample(design, name, Path(trial), base/name):
                totals.append(summary)
                bins.extend(rows)
            print(design, name, "verified", flush=True)
    write(args.out/"profiles.csv", totals)
    write(args.out/"histograms.csv", bins)


if __name__ == "__main__":
    main()
