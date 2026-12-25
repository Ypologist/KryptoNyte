"""Read the event logs produced by cadence.py on the compiled filter."""
import argparse
from collections import Counter
import csv
import json
from pathlib import Path

from build import require, sha
from summary import write


def interval(path, lo, hi):
    with path.open() as stream:
        return [r for r in csv.DictReader(stream, delimiter=" ") if lo < int(r["cycle"]) <= hi]


def measure(cadence, root, label, opt):
    f = root / opt / "fir/z"
    r = json.loads((f / ("verified.json" if label == "one" else "matched.json")).read_text())
    d = cadence / (label+"-"+opt)
    events, stream = (f/"issue", f/"rtl.raw") if (f/"issue").exists() else (d/"execution", d/"retire.raw")
    require(sha(stream) == r["trace_sha256"] and sha(f/"code.bin") == r["sha256"], label)
    lo, hi = r["kernel_start_exclusive"], r["kernel_end"]
    a = interval(events, lo, hi)
    b = interval(f/"retirements", lo, hi)
    require([int(t["cycle"]) for t in a] == list(range(lo+1, hi+1)), label)
    require(len(a) == r["kernel_cycles"] and len(b) == r["kernel_retired"], label)
    require([(int(t["cycle"]), int(pc, 16)) for t in a for pc in t["retire_pcs"].split(",")
             if pc and pc != "-"] == [(int(t["cycle"]), int(t["pc"], 16)) for t in b], label)
    kinds = Counter(int(t["inst"], 16) & 127 for t in b)
    capacity = 16 if label in ("flow64", "pair64") else 8
    require(all(0 <= int(t["rows"]) <= capacity for t in a), label)
    stalls = [t for t in a if int(t["pending"]) and not int(t["issue_mask"])]
    return dict(design=label, opt=opt, cycles=len(a), retired=len(b), loads=kinds[3], stores=kinds[35],
                control=kinds[99]+kinds[103]+kinds[111], corrections=sum(int(t["redirect"]) for t in a),
                full=sum(int(t["rows"]) == capacity for t in a), pending_no_grants=len(stalls),
                full_pending_no_grants=sum(int(t["rows"]) == capacity for t in stalls),
                memory_acks=sum(t["mem"]=="ack" for t in a),
                waits=sum(t["mem"]=="wait" for t in a), trace=r["trace_sha256"])


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("cadence", type=Path)
    p.add_argument("shared", type=Path)
    p.add_argument("local", type=Path)
    p.add_argument("flow", type=Path)
    p.add_argument("pair", type=Path)
    p.add_argument("--large", nargs=2, type=Path, metavar=("FLOW64", "PAIR64"),
                   help="include the two 16-row designs")
    args = p.parse_args()
    cases = [("one",args.shared), ("four",args.local), ("flow",args.flow), ("pair",args.pair)]
    if args.large:
        cases.extend(zip(("flow64", "pair64"), args.large))
    rows = [measure(args.cadence, root, label, opt) for label, root in cases for opt in ("o1","o3")]
    for opt in ("o1","o3"):
        for key in ("trace", "retired", "loads", "stores", "control"):
            require(len({r[key] for r in rows if r["opt"]==opt}) == 1, key)
    write(args.cadence / "filter.csv", rows)


if __name__ == "__main__":
    main()
