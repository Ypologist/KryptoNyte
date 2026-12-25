"""Reconcile same-work runtime with comparable unplaced ASAP7 mapped estimates."""
import argparse
import csv
import json
from pathlib import Path
from statistics import geometric_mean
import sys

from build import ISA, require, sha
from run import profile

sys.path.insert(0, str(Path(__file__).resolve().parents[4] / "physical_design/asap7"))
from report import areas, row  # noqa: E402


def write(path, rows):
    with path.open("w", newline="") as f:
        writer = csv.DictWriter(f, fieldnames=list(dict.fromkeys(k for r in rows for k in r)),
                                lineterminator="\n")
        writer.writeheader()
        writer.writerows(rows)


def clocks(control, dut, lib, lef):
    area = areas(lib, lef)
    readings = {}
    settings = []
    for kind, folder in (("i", control), ("z", dut)):
        settings.append([s for s in (folder / "constraints.sdc").read_text().splitlines()
                         if not s.startswith("#")])
        require(sha(folder / "netlist.v") == (folder / "netlist.sha256").read_text().split()[0],
                folder / "netlist.v")
        readings[kind] = row(folder, area, {})
        readings[kind].update(netlist_sha256=sha(folder / "netlist.v"),
                              rtl_manifest_sha256=sha(folder / "rtl.sha256"))
    require(settings[0] == settings[1], "different expanded timing constraints")
    return readings


def performance(record, timing, kernel=False):
    n, cycles = (record[("kernel_" if kernel else "") + s] for s in ("retired", "cycles"))
    return dict(retired=n, cycles=cycles, ipc=n / cycles, cpi=cycles / n,
                mapped_us=cycles * timing["r2r"] / 1e6,
                interface_limited_us=cycles * timing["overall"] / 1e6)


def checked(out, name, opt, kind, ref):
    d = out / opt / name / kind
    r = json.loads((d / "verified.json").read_text())
    m = json.loads((d / "build.json").read_text())
    require((r["name"], r["opt"], r["isa"]) == (name, opt, ISA[kind]) and
            all(r[k] == v for k, v in m.items()) and r["sha256"] == sha(d / "code.bin"), d)
    require(r["expected"] == int(ref["expected"]) and r["tohost"] == int(ref["tohost"]), d)
    if kind == "i" and name != "fir":
        require(r["sha256"] == ref["image_sha256"] and r["trace_sha256"] == ref["trace_sha256"],
                "unmatched control")
        require(all(r[f] == int(ref[f]) for f in ("retired", "cycles", "issued", "redirects")), d)
    else:
        require(sha(d / "rtl.raw") == r["trace_sha256"], "changed trace")
    counters = profile(d, kind, m, d / "frequencies")
    require(all(v == r[k] for k, v in counters.items()), d)
    if name == "fir":
        require(r["verified_outputs"] == 1024, "missing output checks")
    return r


def pair(data, clocks, name, opt, scope):
    perf = {k: performance(data[k], clocks[k], scope == "kernel") for k in ISA}
    i, z = perf["i"], perf["z"]
    results = dict(name=name, opt=opt, scope=scope)
    for k, fields in perf.items():
        results.update({k + "_" + key: v for key, v in fields.items()})
    results.update(speedup=i["mapped_us"] / z["mapped_us"],
                   cycles_ratio=i["cycles"] / z["cycles"],
                   break_even_ps=clocks["i"]["r2r"] * i["cycles"] / z["cycles"])
    return results


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("chapter", "out", "control", "dut", "lib", "lef"):
        parser.add_argument(name, type=Path)
    parser.add_argument("--focused", action="store_true", help="FIR and archived pair only")
    args = parser.parse_args()
    timing = clocks(args.control, args.dut, args.lib, args.lef)
    write(args.out / "timing.csv", list(timing.values()))
    with (args.chapter / "observations.csv").open() as f:
        ref = {(r["build"], r["program"]): r for r in csv.DictReader(f)
               if r["build"] in ("o1", "o3")}
    cases = {("archive", "dsp"): ref.pop(("o1", "rv32i_bench")),
             **{(o, "fir"): dict(expected=1, tohost=0x80040000) for o in ("o1", "o3")}}
    require(len(ref) == 42, "missing textbook control")
    if not args.focused:
        cases.update(ref)
    programs, pairs = [], []
    for (opt, name), baseline in sorted(cases.items()):
        data = {k: checked(args.out, name, opt, k, baseline) for k in ISA}
        for k, r in data.items():
            programs.append(dict(**r, **{s: v for s, v in performance(r, timing[k]).items()
                                         if s not in r}))
        pairs.append(pair(data, timing, name, opt, "program"))
        if name == "fir":
            pairs.append(pair(data, timing, name, opt, "kernel"))
    label = "diagnostic" if args.focused else "complete"
    write(args.out / (label + "-programs.csv"), programs)
    write(args.out / (label + "-pairs.csv"), pairs)
    if args.focused:
        return
    totals = []
    for o in ("o1", "o3"):
        data = {}
        for k, isa in ISA.items():
            rows = [r for r in programs if r["opt"] == o and r["isa"] == isa and r["name"] != "fir"]
            require(len(rows) == 21 and len({r["name"] for r in rows}) == 21, "incomplete suite")
            data[k] = {field: sum(r[field] for r in rows)
                       for field in ("cycles", "retired", "mulsi", "muldi", "helper_cond",
                                     "helper_jumps", "branches", "jumps", "hw_mul", "hw_mulh",
                                     "hw_mulhsu", "hw_mulhu", "loads", "stores", "redirects")}
            totals.append(dict(opt=o, isa=isa, images=len(rows), gm_ipc=geometric_mean(
                r["ipc"] for r in rows), **(data[k] | performance(data[k], timing[k]))))
        speed = [r["speedup"] for r in pairs if r["opt"] == o and r["name"] != "fir"]
        for r in totals[-2:]:
            r.update(gm_speedup=geometric_mean(speed), z_faster=sum(x > 1 for x in speed),
                     same_work_speedup=totals[-2]["mapped_us"] / totals[-1]["mapped_us"])
    write(args.out / "totals.csv", totals)


if __name__ == "__main__":
    main()
