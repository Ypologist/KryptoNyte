"""Check a separate FIR call interval with the original product-study checker."""
import argparse
import csv
from pathlib import Path
import re
import subprocess
import sys

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "d7mul"))
from run import kernel, require, sha


def interval(path, checked):
    """Count actual port events in the open/closed retirement-clock interval."""
    counts = dict.fromkeys(("clocks", "eligible", "unproven", "port_load", "port_store",
                            "successful", "simultaneous", "covered", "ordered_reads",
                            "ordered_writes", "rob_block", "no_issue", "no_retirement"), 0)
    with path.open() as stream:
        for r in csv.DictReader(stream, delimiter=" "):
            if not checked["kernel_start_exclusive"] < int(r["cycle"]) <= checked["kernel_end"]:
                continue
            counts["clocks"] += 1
            counts["rob_block"] += int(r["rob_block"])
            counts["no_issue"] += r["issue_mask"] == "0"
            counts["no_retirement"] += r["retire_pcs"] == "-"
            counts["ordered_reads"] += r["mem"] == "ack" and r["ordered_store"] == "0"
            counts["ordered_writes"] += int(r["ordered_store"])
            primary, secondary = int(r["primary"]), int(r["secondary"])
            counts["simultaneous"] += primary & secondary & 1
            for port, state in enumerate((primary, secondary)):
                if state & 16:
                    counts["eligible"] += 1
                    if state & 1:
                        counts["successful"] += 1
                        counts["covered"] += bool(state & 2)
                    elif (state & 14) == 8:
                        # Includes a store leaving on the lookup boundary.
                        counts["unproven"] += 1
                    else:
                        # No injected delays in this experiment. An otherwise
                        # safe denial must be port zero losing to head service.
                        require(port == 0 and r["mem"] == "ack", "unexplained FIR denial")
                        counts["port_store" if r["ordered_store"] == "1" else "port_load"] += 1
    require(counts["clocks"] == checked["kernel_cycles"], "incomplete FIR port trace")
    return counts


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("manifest", type=Path)
    p.add_argument("images", type=Path)
    p.add_argument("output", type=Path)
    p.add_argument("simulators", type=Path, nargs="+")
    p.add_argument("--observe", action="store_true",
                   help="capture the private port counters on each timed FIR clock")
    p.add_argument("--adjacent", action="store_true", help="permit shared call/return edges and record them")
    args = p.parse_args()
    with args.manifest.open() as f:
        cases = [r for r in csv.DictReader(f) if r["name"] == "fir"]
    require(len(cases) == 2 and {r["opt"] for r in cases} == {"o1","o3"}, "FIR cohort")
    rows, counters = [], []
    for case in cases:
        src = args.images / case["opt"] / "fir/z"
        image = src / "code.bin"
        require(sha(image) == case["sha256"], "wrong FIR image")
        for sim in args.simulators:
            out = args.output / sim.name / case["opt"]
            out.mkdir(parents=True, exist_ok=True)
            trace, raw, log = out / "retirements", out / "rtl.raw", out / "rtl.log"
            execution = out / "execution"
            extra = ["--execution", execution] if args.observe else []
            with raw.open("wb") as output:
                subprocess.run([sim.resolve(), "--bin", image, "--tohost", case["tohost"],
                                "--max-cycles", case["limit"], "--trace", trace, "--log", log, *extra],
                               stdout=output, check=True)
            fields = dict(re.findall(r"(\w+)=(\d+)", log.read_text()))
            require(sha(raw) == case["trace_sha256"] and fields["result"] == case["expected"]
                    and fields["retired"] == case["retired"], "wrong FIR output or stream")
            checked = kernel(src, trace, raw, adjacent=args.adjacent)
            for field in ["kernel_retired","kernel_mul","kernel_branches","verified_outputs"]:
                require(checked[field] == int(case[field]), f"FIR mismatch on {field}")
            if args.observe:
                counters.append(dict(core=sim.name, opt=case["opt"], **interval(execution, checked)))
            rows.append(dict(core=sim.name, opt=case["opt"], image=sha(image), trace=sha(raw),
                             cycles=fields["cycles"], **checked))
    with (args.output / "fir.csv").open("w") as f:
        w = csv.DictWriter(f, list(rows[0]), lineterminator="\n")
        w.writeheader()
        w.writerows(rows)
    if counters:
        with (args.output / "ports.csv").open("w") as f:
            w = csv.DictWriter(f, list(counters[0]), lineterminator="\n")
            w.writeheader()
            w.writerows(counters)


if __name__ == "__main__":
    main()
