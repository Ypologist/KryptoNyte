"""Compare additional D7 product designs against local C on exactly its 45 streams."""
import argparse
from collections import Counter
from pathlib import Path
import re
from statistics import geometric_mean

from build import require, sha
from lane_report import cases, data, rate
from summary import areas, row, write


def clock(folder, lib, lef):
    # Extra event outputs get the very same constraints as other outputs.
    inv = re.search(r"Inventory (\d+) registers (\d+) data_inputs (\d+) outputs",
                    (folder / "sta.log").read_text())
    regs, inputs, outputs = map(int, inv.groups())
    constraints = Counter(line.split(" [")[0] for line in
                          (folder / "constraints.sdc").read_text().splitlines()
                          if line and not line.startswith(("#", "current_design ")))
    require(constraints == {"create_clock -name clk -period 1000.0000": 1,
            "set_input_delay 0.0000 -clock": inputs, "set_input_transition 50.0000": inputs,
            "set_output_delay 0.0000 -clock": outputs, "set_load -pin_load 2.0000": outputs},
            "constraint mismatch")
    values = row(folder, areas(lib, lef), {})
    require(regs == values["flops"] and inputs == 168 and outputs >= 747, "port coverage")
    net = sha(folder/"netlist.v")
    require(net == (folder/"netlist.sha256").read_text().split()[0], "netlist")
    return dict(**values, netlist_sha256=net, rtl_manifest_sha256=sha(folder/"rtl.sha256"),
                input_bits=inputs, output_bits=outputs)


def counters(path):
    return {k: int(v) for k, v in re.findall(r"(\w+)=(\d+)", path.read_text())}


def main():
    p = argparse.ArgumentParser(description=__doc__)
    for arg in ("lib", "lef", "pairs", "out"):
        p.add_argument(arg, type=Path)
    p.add_argument("--case", nargs=2, action="append", required=True, metavar=("TOP", "TRIAL"))
    args = p.parse_args()
    args.out.mkdir(parents=True, exist_ok=True)
    timings, stages, runs, micro, totals = [], [], [], [], []
    opportunities = {(r["opt"], r["name"], r["scope"]): int(r["distinct_other"]) for r in data(args.pairs)}
    require(args.case[0][0] == "mul4" and len(opportunities)==53, "need local C first")
    for name, directory in args.case:
        d = Path(directory)
        t = clock(d/"mapped"/name, args.lib, args.lef)
        timings.append(t)
        groups = data(d/"budgets/budget.csv")
        require(sum(int(g["registers"]) for g in groups) == t["flops"] and
                max(float(g["period_ps"]) for g in groups) == t["r2r"], name)
        stages.extend(dict(design=name, **g) for g in groups)
        cases_now = cases(d/"z/runs.csv", 45)
        demos = data(d/"products/products.csv")
        sim_digest = sha(d/"sim")
        if len(timings)==1:
            control, control_demos = cases_now, demos
        require(cases_now.keys()==control.keys() and len(demos)==len(control_demos)==6, "cohort")
        for a, b in zip(control_demos, demos):
            require(all(a[k] == b[k] for k in ("name", "program_retired", "kernel_retired",
                    "products", "checked_outputs", "image_sha256", "trace_sha256")), b)
            log = counters(d/"products"/b["name"]/"log")
            linked = log.get("linkedRetired", 0)
            require(linked <= opportunities["assembly", b["name"], "kernel"], b)
            micro.append(dict(design=name, **b, linked=linked,
                              reg_us=int(b["cycles"])*t["r2r"]/1e6))
        for (opt, program), r in cases_now.items():
            folder = d/"z"/opt/program/"z"
            a = control[opt, program]
            require(all(a[k] == r[k] for k in ("retired", "sha256", "trace_sha256", "expected",
                        "tohost", "kernel_retired", "verified_outputs", "isa", "hw_mul",
                        "hw_mulh", "hw_mulhu", "hw_mulhsu", "loads", "stores", "branches")), program)
            require((folder/"sim.sha256").read_text().strip()==sim_digest and
                    sha(folder/"code.bin")==r["sha256"], program)
            log = counters(folder/"rtl.log")
            require(log["result"]==int(r["expected"]) and
                    all(int(r[k])==log[k] for k in ("cycles", "retired", "issued")), program)
            fired, linked = log.get("linkedGrants", 0), log.get("linkedRetired", 0)
            eligible = opportunities[opt, program, "program"]
            require(0 <= linked <= min(fired, eligible), program)
            hist = {"retire"+str(i): log["group"+str(i)] for i in range(5)}
            require(sum(hist.values())==log["cycles"] and
                    sum(i*n for i,n in enumerate(hist.values()))==log["retired"], program)
            for window in (["", "kernel_"] if program=="fir" else [""]):
                scope = "kernel" if window else "program"
                if window:
                    # All MULs in fir.c are inside the kernel, the harness uses adds and shifts.
                    require(r["kernel_mul"] == r["hw_mul"] == "4096" and
                            eligible == opportunities[opt, program, scope], "FIR window")
                rates = rate(r, t, window)
                curr = dict(design=name, opt=opt, name=program, scope=scope, **rates,
                            speedup_c=rate(a, timings[0], window)["reg_us"]/rates["reg_us"],
                            image=r["sha256"], trace=r["trace_sha256"], eligible=eligible,
                            fused=linked, operations=rates["retired"]-linked,
                            granted_pairs="" if window else fired,
                            grants="" if window else log["issued"], **({} if window else hist))
                runs.append(curr)
        for opt in ("o1", "o3"):
            cohort = [r for r in runs if r["design"]==name and r["opt"]==opt and r["name"]!="fir"]
            require(len(cohort)==21, opt)
            counts = {k: sum(r[k] for r in cohort) for k in
                      ("cycles","retired","eligible","fused","operations","grants","granted_pairs")}
            totals.append(dict(design=name, opt=opt, **counts,
                               gm_ipc=geometric_mean(r["ipc"] for r in cohort),
                               wins_c=sum(r["speedup_c"]>1 for r in cohort),
                               speedup_c=sum(r["speedup_c"]*r["reg_us"] for r in cohort) /
                                         sum(r["reg_us"] for r in cohort)))
            totals[-1].update(rate(counts, t))
    for label, rows in (("time", runs), ("timing", timings), ("stages", stages),
                        ("micro", micro), ("totals", totals)):
        write(args.out / (label+".csv"), rows)


if __name__ == "__main__":
    main()
