"""Validate the four-lane trials and compare time per equal algorithm input."""
import argparse
import csv
from pathlib import Path
from statistics import geometric_mean

from build import require, sha
from summary import clocks, write


# The source revisions in README.md generate these sorted SV manifests.
RTL = {
    "i": "32d11c9175b562cf905c74af4c0aebe39b6d4fc930e64c5f4619980e46f0a1d0",
    "one": "fd4108807b7faaf4596889db11100c88e895885eafa2ae8c7301f0cebc7e96f7",
    "1": "031adaf9020b6ec366118729842ad74104e2a776a316193d872e81e39c61504d",
    "2": "104aeef46b9ca8a7097760522e01f97b973af32b663612a559300250819582f5",
    "3": "69137ee63827601b422223fb022c92df448ec6c0b301043fa83f7d789d1cef8b",
}


def data(path):
    with path.open() as f:
        return list(csv.DictReader(f))


def key(r):
    return r["opt"], r["name"]


def cases(path, n):
    rows = data(path)
    result = {key(r): r for r in rows}
    require(len(result) == len(rows) == n, path)
    return result


def rate(r, clock, window=""):
    n, c = int(r[window + "retired"]), int(r[window + "cycles"])
    return dict(retired=n, cycles=c, ipc=n/c, cpi=c/n,
                reg_us=c*float(clock["r2r"])/1e6, all_us=c*float(clock["overall"])/1e6)


def main():
    p = argparse.ArgumentParser(description=__doc__)
    for field in ("shared", "products", "mapped", "lib", "lef", "out"):
        p.add_argument(field, type=Path)
    p.add_argument("--trials", type=Path, nargs="+", required=True)
    p.add_argument("--chosen", required=True)
    args = p.parse_args()
    args.out.mkdir(parents=True, exist_ok=True)
    trials = {d.name: d for d in args.trials}
    require(len(args.trials) == 3 and set(trials) == {"1", "2", "3"}
            and args.chosen in trials, "trial names")
    baseline = data(args.shared / "complete-programs.csv")
    controls = {key(r): r for r in baseline if r["isa"] == "rv32i"}
    one = {key(r): r for r in baseline if r["isa"] == "rv32i_zmmul"}
    four = cases(trials[args.chosen] / "z/runs.csv", 45)
    require(len(baseline) == 90 and controls.keys() == one.keys() == four.keys(), "cohort")
    old = data(args.shared / "timing.csv")
    timing = dict(i=old[0], one=old[1])
    for name, record in timing.items():
        require(record["rtl_manifest_sha256"] == RTL[name], "control input")
    speeds, paths, pilots, micro = [], [], [], []
    refs = data(args.products / "products.csv")
    require(len(refs) == len({r["name"] for r in refs}) == 6, "missing microbenchmarks")
    for d in args.trials:
        folder = d / "mapped/mul4"
        t = clocks(args.mapped, folder, args.lib, args.lef)
        for field in ("r2r", "overall", "netlist_sha256", "um2"):
            require(str(t["i"][field]) == timing["one"][field], "changed shared timing")
        clock = t["z"]
        require(clock["rtl_manifest_sha256"] == RTL[d.name], d)
        timing["lane" + d.name] = clock
        stage = data((d / ("cuts" if (d / "cuts").is_dir() else "budgets")) / "budget.csv")
        require(sum(int(x["registers"]) for x in stage) == int(clock["flops"]) and
                max(float(x["period_ps"]) for x in stage) == float(clock["r2r"]), "coverage")
        paths.extend(dict(trial=d.name, **x) for x in stage)
        subset = cases(d / "z/pilot.csv", 7)
        for k, r in subset.items():
            require(r == four[k], (k, "changed cadence or trace"))
            require((d / "z" / k[0] / k[1] / "z/sim.sha256").read_text().strip()
                    == sha(d / "sim"), "different simulator")
            pilots.append(dict(trial=d.name, opt=k[0], name=k[1], **rate(r, clock)))
        m = data(d / "products/products.csv")
        require(len(m) == len(refs), "missing products")
        if micro:
            require(m == previous, "different diagnostic behavior after arithmetic retiming")
        previous = m
        for a, b in zip(refs, m):
            require(all(a[s] == b[s] for s in ("name", "image_sha256", "trace_sha256",
                                                "program_retired", "kernel_retired", "products",
                                                "checked_outputs")), "different program")
            if b["name"] in ("mul", "halves"):
                require(int(a["longest_peak_run"]) == 4096 and int(b["peak"]) == 4 and
                        int(b["longest_peak_run"]) >= 2, "peak rate")
            if b["name"] == "recurrence":
                require(a["adjacent_grant_gaps"] == "4*4095" and
                        b["adjacent_grant_gaps"] == "5*4095", "multiply recurrence")
            micro.append(dict(trial=d.name, **b, one_cycles=a["cycles"],
                              one_grant_rate=a["grant_rate"],
                              one_reg_us=int(a["cycles"])*float(timing["one"]["r2r"])/1e6,
                              four_reg_us=int(b["cycles"])*clock["r2r"]/1e6))
    timing["four"] = timing["lane"+args.chosen]
    for k, f in sorted(four.items()):
        a, b = controls[k], one[k]
        chosen = trials[args.chosen]
        require((chosen / "z" / k[0] / k[1] / "z/sim.sha256").read_text().strip()
                == sha(chosen / "sim"), "different simulator")
        require(a["expected"] == b["expected"] == f["expected"] and
                a["tohost"] == b["tohost"] == f["tohost"], k)
        require(all(f[n] == b[n] for n in ("name", "sha256", "isa", "trace_sha256", "retired",
                     "branches", "jumps", "loads", "stores", "hw_mul", "hw_mulh", "hw_mulhsu",
                     "hw_mulhu", "mulsi", "muldi", "helper_cond", "helper_jumps")), k)
        require(sha(args.shared / k[0] / k[1] / "z/code.bin") == f["sha256"], "changed input")
        for window in (["", "kernel_"] if f["name"] == "fir" else [""]):
            if window:
                require(a["verified_outputs"] == b["verified_outputs"] == f["verified_outputs"]
                        == "1024" and b["kernel_retired"] == f["kernel_retired"], k)
            g = dict(opt=k[0], name=k[1], scope="kernel" if window else "program",
                     expected=f["expected"], i_image=a["sha256"], z_image=f["sha256"],
                     i_trace=a["trace_sha256"], z_trace=f["trace_sha256"])
            for variant, row in zip(("i", "one", "four"), (a, b, f)):
                g.update({variant+"_"+n: x for n, x in rate(row, timing[variant], window).items()})
            g.update(vs_i=g["i_reg_us"]/g["four_reg_us"], vs_one=g["one_reg_us"]/g["four_reg_us"],
                     parity_ps=g["i_reg_us"]*1e6/g["four_cycles"])
            speeds.append(g)
    totals = []
    for o in ("o1", "o3"):
        paired = [r for r in speeds if r["opt"] == o and r["name"] != "fir"]
        require(len(paired) == 21, o)
        for variant in ("i", "one", "four"):
            counts = {k: sum(r[variant+"_"+k] for r in paired) for k in ("retired", "cycles")}
            totals.append(dict(opt=o, design=variant, images=len(paired),
                               **rate(counts, timing[variant]),
                               gm_ipc=geometric_mean(r[variant+"_ipc"] for r in paired),
                               gm_vs_i=geometric_mean(r["i_reg_us"]/r[variant+"_reg_us"] for r in paired),
                               faster_i=sum(r[variant+"_reg_us"] < r["i_reg_us"] for r in paired),
                               faster_one=sum(r[variant+"_reg_us"] < r["one_reg_us"] for r in paired)))
    write(args.out / "time.csv", speeds)
    write(args.out / "totals.csv", totals)
    write(args.out / "timing.csv", [dict(design=k, **t) for k, t in timing.items() if k != "four"])
    write(args.out / "stages.csv", paths)
    write(args.out / "micro.csv", micro)
    write(args.out / "pilots.csv", pilots)


if __name__ == "__main__":
    main()
