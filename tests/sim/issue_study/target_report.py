"""Verify target-prediction measurements using the frozen D7/Sustained controls."""
import argparse
from pathlib import Path
from statistics import geometric_mean

from call_report import ROOT, areas, physical, read_csv, require, write
from report import row
import steering
from retirement_report import COUNTERS, HARDWARE as CONTROLS, unique

# Digest of sorted RTL input manifests, distinct from a netlist digest.
HARDWARE = {
    "btb": "e849a4ac7b9aecae76a30f354b95bdab4bfbe09199ef22363fd77b72fd98c14a",
    "btbif": "a0a8469418aa53e8a4e5dd09c6e3aabf9e12bc6387af242df794ead37cce5182",
    "ras": "400ad97bd3171f3d67b5e7dc7059751a0bbd4c90589a19a8c9b370532389a354",
    "stack": "a72d389d67fb76cbfbee6b8522bf72a317cf0cfc7f8d6f9f2102e4a792c58f29",
    "ahead": "0276dc05b8883766d63e11d305ca4761f367e5344f3ada81119027205b574489",
}
PORTS = {"btb": 749, "btbif": 749, "ras": 751, "stack": 749, "ahead": 751}
TARGETS = ("conditional jal jalr returns branchMiss jalrMiss btbHit btbWrong returnHit "
           "returnWrong rasHit rasWrong").split()
BASES = ("drain", "sustained")


def timing(args):
    area = areas(args.liberty, args.lef)
    times, stages = {}, []
    for core in HARDWARE:
        entry, groups = physical(core, args, area, HARDWARE, outputs=PORTS[core])
        full = row(args.mapped / core, area, {})
        for kind in ("inputs", "outputs", "through", "memory", "issue", "rename", "writeback"):
            for suffix in ("", "_from", "_to"):
                k = kind + suffix
                entry[k] = full.get(k, "")
        times[core] = entry
        stages.extend(groups)
    write(args.out / "timing.csv", list(times.values()))
    write(args.out / "stages.csv", stages)
    for r in read_csv(args.controls / "timing.csv"):
        c = r["core"]
        if c in BASES:
            require(r["rtl_sha256"] == CONTROLS[c] and c not in times, "control RTL")
            times[c] = r
    require(all(c in times for c in BASES), "missing control")
    return times


def counters(r, b, control):
    a = {k: int(r[k]) for k in COUNTERS}
    a.update({k: int(b[k]) for k in TARGETS[:4]})
    if control:
        a.update({k: 0 for k in TARGETS[4:]})
        a.update(branchMiss=int(b["conditional_redirects"]), jalrMiss=a["jalr"])
    else:
        for k in TARGETS[4:]:
            a[k] = int(r.get(k, 0)) if k.startswith("ras") else int(r[k])
        require(int(r["branches"]) == a["conditional"] and int(r["jalr"]) == a["jalr"]
                and int(r["returns"]) == a["returns"], "control flow changed")
    require(a["redirects"] == a["branchMiss"] + a["jalrMiss"] and
            0 <= a["branchMiss"] <= a["conditional"], "redirect attribution")
    require(0 <= a["btbWrong"] <= a["btbHit"] and 0 <= a["rasWrong"] <= a["rasHit"]
            and a["btbHit"] + a["rasHit"] <= a["jalr"] and
            a["jalrMiss"] == a["jalr"] - a["btbHit"] + a["btbWrong"]
            - a["rasHit"] + a["rasWrong"], "target validation")
    require(0 <= a["returnWrong"] <= a["returnHit"] <= a["btbHit"]
            and a["returnHit"] + a["rasHit"] <= a["returns"], "return attribution")
    groups = [a["group" + str(i)] for i in range(5)]
    require(sum(groups) == a["cycles"] and sum(i * g for i, g in enumerate(groups)) ==
            a["retired"] and a["recoveryBubbles"] <= a["group0"], "cycle accounting")
    return a


def metrics(a, times, c, base):
    ps = float(times[c]["r2r"])
    ms = a["cycles"] * ps * 1e-9
    return dict(ipc=f'{a["retired"]/a["cycles"]:.9f}', ms=f"{ms:.9f}",
                period_ps=f"{ps:.4f}", mhz=f"{1e6/ps:.6f}",
                speedup=f'{base * float(times["sustained"]["r2r"]) * 1e-9/ms:.9f}',
                mpki=f'{1000*a["redirects"]/a["retired"]:.7f}')


def main():
    p = argparse.ArgumentParser(description=__doc__)
    for k in ("mapped", "budgets", "liberty", "lef", "work", "reference", "controls", "out"):
        p.add_argument("--" + k, type=Path, required=True)
    p.add_argument("--generated", type=Path, default=ROOT / "rtl/DeepNyte/rv32i/generated")
    p.add_argument("--targets", type=Path, default=ROOT / "rtl/DeepNyte/rv32i/target")
    p.add_argument("--timing-only", action="store_true")
    args = p.parse_args()
    args.out.mkdir(parents=True, exist_ok=True)
    times = timing(args)
    steering.directed(args.targets, args.out)
    if args.timing_only:
        return
    def matched(rows):
        return unique([r for r in rows if r["build"] in {"o1", "o3"}], 43)
    ref = matched(read_csv(args.reference))
    baseline = matched(read_csv(args.work / "profile/baseline.csv"))
    controls = read_csv(args.controls / "suite.csv")
    results = {}
    for c in BASES:
        results[c] = matched([dict(r, program=r["name"], trace_sha256=r["trace"])
                              for r in controls if r["core"] == c])
    for c in HARDWARE:
        results[c] = unique(read_csv(args.work / c / "runs.csv"), 43)
    require(results["btb"] == results["btbif"], "fetch retiming changed a result or counter")
    suite, summary = [], []
    for c, runs in results.items():
        require(runs.keys() == ref.keys() == baseline.keys(), "image cohort")
        for key, r in sorted(runs.items()):
            expect = ref[key]
            require(r["result"] == expect["expected"] and all(r[k] == expect[k] for k in
                    ("retired", "trace_sha256", "image_sha256", "taken")), f"{c} stream {key}")
            a = counters(r, baseline[key], c in BASES)
            if c in {"ras", "stack", "ahead"}:
                require("rasHit" in r and "rasWrong" in r, "missing return observations")
                if c in {"stack", "ahead"}:
                    require(a["btbHit"] == 0, "unexpected fallback")
            base = int(results["sustained"][key]["cycles"])
            suite.append(dict(core=c, build=key[0], name=key[1], result=r["result"],
                              trace=r["trace_sha256"], image_sha256=r["image_sha256"],
                              **a, **metrics(a, times, c, base)))
        for build, size in (("o1", 22), ("o1", 21), ("o3", 21)):
            rows = [r for r in suite if r["core"] == c and r["build"] == build and
                    (size == 22 or r["name"] != "rv32i_bench")]
            require(len(rows) == size, "unmatched program")
            sums = {k: sum(r[k] for r in rows) for k in COUNTERS + TARGETS}
            base = sum(int(results["sustained"][build, r["name"]]["cycles"]) for r in rows)
            gm = geometric_mean(r["retired"]/r["cycles"] for r in rows)
            summary.append(dict(core=c, build=build, images=size, **sums,
                                **metrics(sums, times, c, base), gm_ipc=f"{gm:.9f}"))
    steering.accounts(results, times, args.out)
    write(args.out / "suite.csv", suite)
    write(args.out / "summary.csv", summary)


if __name__ == "__main__":
    main()
