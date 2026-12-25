"""Reconcile speculative transfers with retired corrections and ordered RV32I traces."""
import argparse
import csv
from hashlib import sha256
from pathlib import Path
from statistics import geometric_mean

from call_report import ROOT, areas, physical, read_csv, require, write
from report import row
from retirement_report import unique
from target_report import HARDWARE as CONTROLS, counters

HARDWARE = {
    "prefix": "a9a8a1c2d9c5d2d06aae2e11eec68a69841acba9fb76a721de6606b5a6667c9c",
    "checkpoint": "d01b536f377e0a14abdb1597e31c4743a9ddfe4b0244f6e28d1dc1f7315164b2",
}
COLUMNS = "parked earlyUsed earlyWrong controlIssue0 controlIssue1 controlIssue2 controlIssue3 controlIssue4"
GROUPS = (("o1", 22), ("o1", 21), ("o3", 21))


def account(r, reference, profile):
    require(all(r[k] == reference[k] for k in ("image_sha256", "trace_sha256", "retired", "taken"))
            and r["result"] == reference["expected"], "different retirement stream")
    a = {key: int(r[key]) for key in COLUMNS.split()}
    a.update({key: int(r[key]) for key in
              ("redirects", "repairs", "repairedMisses", "retiredMisses", "late", "recoveries")})
    require(a["repairedMisses"] <= a["repairs"] and
            a["redirects"] == a["repairs"] + a["late"] and
            a["recoveries"] == a["retiredMisses"] == a["repairedMisses"] + a["late"] and
            a["earlyUsed"] + a["earlyWrong"] <= a["late"], "repair identity")
    # Target accuracy uses only instructions in architectural order. Keep
    # the raw redirection count, including canceled repairs, in the output.
    stats = counters(dict(r, redirects=str(a["retiredMisses"])), profile, False)
    require(stats["btbHit"] == 0 and stats["prfFull"] == 0 and
            stats["branchMiss"] >= a["repairedMisses"], "unexpected resource or correction")
    controls = [a[f"controlIssue{i}"] for i in range(5)]
    grants = sum(n*i for i, n in enumerate(controls))
    require(sum(controls) == stats["cycles"] and
            stats["conditional"] + stats["jal"] + stats["jalr"] <= grants <= stats["issued"],
            "control grants")
    return {**stats, **a, "canceled": a["repairs"]-a["repairedMisses"], "controlGrants": grants}


def directed(file):
    with file.open() as f:
        trace = list(csv.DictReader(f, delimiter=" "))
    require(all(int(r["cycle"]) == t for t, r in enumerate(trace, 1)), "execution clock")
    require(trace[16]["issue_pcs"].startswith("80000040,") and trace[21]["repair"] == "1"
            and trace[21]["mem"] == "wait" and trace[22]["fetch_pc"] == "80000030"
            and trace[28]["issue_pcs"].startswith("80000030,") and
            trace[39]["retire_pcs"] == "80000040," and trace[39]["repaired_miss"] == "1"
            and trace[40]["retire_pcs"] == "-" and trace[41]["retire_pcs"].startswith("80000030,"),
            "first repaired loop")
    require([r["cycle"] for r in trace[:40] if r["repair"] == "1"] == ["22", "38"] and
            all(r["redirect"] == "0" for r in trace[39:42]), "independent repair")
    return [trace[t-1] for t in (17, 22, 23, 27, 29, 33, 38, 39, 40, 41, 42)]


def main():
    p = argparse.ArgumentParser(description=__doc__)
    for k in ("mapped", "budgets", "liberty", "lef", "work", "reference", "controls", "out"):
        p.add_argument("--" + k, type=Path, required=True)
    project = ROOT / "rtl/DeepNyte/rv32i"
    p.add_argument("--generated", type=Path, default=project / "generated")
    p.add_argument("--targets", type=Path, default=project / "target")
    p.add_argument("--timing-only", action="store_true")
    p.add_argument("--name", choices=tuple(HARDWARE), default="checkpoint")
    args = p.parse_args()
    args.out.mkdir(parents=True, exist_ok=True)
    area = areas(args.liberty, args.lef)
    times, stages, timeline = {}, [], []
    for c in (args.name,):
        entry, groups = physical(c, args, area, HARDWARE, outputs=759)
        full = row(args.mapped / c, area, {})
        for kind in ("inputs", "outputs", "through", "memory", "issue", "rename", "writeback"):
            for suffix in ("", "_from", "_to"):
                key = kind + suffix
                entry[key] = full.get(key, "")
        times[c] = entry
        stages.extend(groups)
        file = args.targets / c / "speculation.6.exec"
        digest = sha256(file.read_bytes()).hexdigest()
        timeline.extend(dict(core=c, sha256=digest, **r) for r in directed(file))
    write(args.out / "timing.csv", list(times.values()))
    write(args.out / "stages.csv", stages)
    write(args.out / "timeline.csv", timeline)
    if args.timing_only:
        return
    control = [r for r in read_csv(args.controls / "timing.csv") if r["core"] == "ahead"]
    require(len(control) == 1 and control[0]["rtl_sha256"] == CONTROLS["ahead"], "control clock")
    base_ps = float(control[0]["r2r"])
    base = unique([dict(r, program=r["name"]) for r in read_csv(args.controls / "suite.csv")
                   if r["core"] == "ahead"], 43)

    def matched(file):
        return unique([r for r in read_csv(file) if r["build"] in {"o1", "o3"}], 43)

    reference = matched(args.reference)
    profile = matched(args.work / "profile/baseline.csv")
    require(base.keys() == profile.keys() == reference.keys(), "control cohort")
    suite, summary = [], []
    for c in (args.name,):
        runs = unique(read_csv(args.work / c / "runs.csv"), 43)
        require(runs.keys() == base.keys(), "program set")
        ps = times[c]["r2r"]
        for key, r in sorted(runs.items()):
            b = base[key]
            require(b["trace"] == r["trace_sha256"] and b["image_sha256"] == r["image_sha256"]
                    and b["retired"] == r["retired"] and float(b["period_ps"]) == base_ps,
                    "different Ahead control")
            a = account(r, reference[key], profile[key])
            gap = int(b["recoveryBubbles"]) - a["recoveryBubbles"]
            saved = int(b["cycles"]) - a["cycles"]
            a.update(saved=saved, gap_saved=gap, other_saved=saved-gap)
            t = a["cycles"] * ps
            suite.append(dict(core=c, build=key[0], name=key[1], result=r["result"],
                              trace=r["trace_sha256"], image_sha256=r["image_sha256"], **a,
                              period_ps=f"{ps:.4f}", ipc=f'{a["retired"]/a["cycles"]:.9f}',
                              time_us=f"{t/1e6:.9f}", speedup=f'{int(b["cycles"])*base_ps/t:.9f}'))
        for build, count in GROUPS:
            cases = [r for r in suite if r["core"] == c and r["build"] == build and
                     (count == 22 or r["name"] != "rv32i_bench")]
            require(len(cases) == count, "paired source coverage")
            sums = {k: sum(r[k] for r in cases) for k in a}
            instructions, cycles = sums["retired"], sums["cycles"]
            elapsed = cycles * ps * 1e-9
            control_time = (cycles+sums["saved"]) * base_ps * 1e-9
            gm = geometric_mean(r["retired"]/r["cycles"] for r in cases)
            summary.append(dict(core=c, build=build, images=count, **sums,
                                ipc=f"{instructions/cycles:.9f}", gm_ipc=f"{gm:.9f}",
                                r2r_ps=f"{ps:.4f}", r2r_ms=f"{elapsed:.9f}",
                                speedup=f"{control_time/elapsed:.9f}",
                                faster=sum(float(r["speedup"]) > 1 for r in cases)))
    write(args.out / "suite.csv", suite)
    write(args.out / "summary.csv", summary)


if __name__ == "__main__":
    main()
