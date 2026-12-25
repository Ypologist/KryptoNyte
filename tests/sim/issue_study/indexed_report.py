"""Reconcile D7 and indexed D7 on full retirement streams and positive controls."""
import argparse
from hashlib import sha256
import json
import os
from pathlib import Path

from call_report import ROOT, RTL, areas, metrics, physical, read_csv, require, write
from check_indexed import compare, stats

HARDWARE = {"drain": RTL["drain"],
            "indexed": "e6efe891a9b8d0812a58d2212ace9df85b8a6008a7bcbf12269ff63c4ce41893"}
FAMILIES = set("luiAddi auipcAddi scaledAdd indexedLoad indexedZero shifts equalShift zext16 sext16 zext8 sext8".split())


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("census", "controls", "mapped", "budgets", "liberty", "lef", "out"):
        parser.add_argument("--" + name, type=Path, required=True)
    parser.add_argument("--generated", type=Path, default=ROOT / "rtl/DeepNyte/rv32i/generated")
    parser.add_argument("--study", type=Path, default=ROOT / "tests/sim/build/study")
    args = parser.parse_args()
    lib = areas(args.liberty, args.lef)
    manifest = json.loads((args.study / "manifest.json").read_text())
    references = json.loads((args.study / "measurements.json").read_text())
    raw = read_csv(args.census)
    counts = {(r["name"], r["family"]): r for r in raw}
    require(len(manifest) == 22 and references.keys() == manifest.keys() and
            len(counts) == len(raw) and set(counts) == {(k, f) for k in manifest for f in FAMILIES},
            "Unexpected census or workload set")
    for (name, family), r in counts.items():
        require(r["trace"] == references[name]["1"]["trace"] and
                int(r["retired"]) == manifest[name]["retired"] and
                0 <= int(r["sites"]) <= int(r["dynamic"]) <= int(r["retired"]) and
                0 <= int(r["overwrite"]) <= int(r["dynamic"]), f"{name}/{family}")
    times, paths, suite = {}, [], []
    for core in HARDWARE:
        times[core], groups = physical(core, args, lib, HARDWARE)
        paths.extend(groups)
        runs = json.loads((args.study / (core + ".json")).read_text())
        require(runs.keys() == manifest.keys(), f"Incomplete cohort for {core}")
        for name, trial in sorted(runs.items()):
            m, baseline = manifest[name], references[name]["1"]
            image = (Path(os.environ["BOOK"]) / "src/test/resources/benchmark"
                     if name == "rv32i_bench" else args.study) / (name + ".bin")
            require(sha256(image.read_bytes()).hexdigest() == m["sha256"], name)
            log = stats(args.study / f"{name}.{core}_sim.log")
            require(dict(log, trace=baseline["trace"]) == trial and
                    trial["retired"] == m["retired"] == baseline["retired"] and
                    trial["result"] == m["expected"] == baseline["result"], f"{core}/{name} stream")
            eligible = int(counts[name, "indexedZero"]["dynamic"])
            if core == "drain":
                require(log["fusedCalls"] == 0 and "indexedLoads" not in log, "Wrong D7 control")
                log.update(indexedLoads=0, eligibleLoads=eligible)
            require(log["eligibleLoads"] == eligible and 0 <= log["indexedLoads"] <= eligible,
                    f"{name} eligibility")
            fields = ("retired cycles eligibleLoads indexedLoads macros issued fetchEdges forwarded "
                      "memConflict redirects robFull prfFull contention result")
            suite.append(dict(core=core, name=name, image_sha256=m["sha256"], trace=trial["trace"],
                              **{k: log[k] for k in fields.split()},
                              **metrics(log, times[core], "indexedLoads")))
    controls = compare(args.controls)
    for r in controls:
        r.update(metrics(r, times[r["core"]], "indexedLoads"))
    args.out.mkdir(parents=True, exist_ok=True)
    for name, rows in [("census", raw), ("suite", suite), ("controls", controls),
                       ("timing", list(times.values())), ("stages", paths)]:
        write(args.out / (name + ".csv"), rows)
        print(name, len(rows))
    for core in HARDWARE:
        def total(key):
            return sum(r[key] for r in suite if r["core"] == core)
        cycles = total("cycles")
        print(core, {k: total(k) for k in "cycles retired eligibleLoads indexedLoads macros issued fetchEdges".split()},
              "IPC", total("retired")/cycles, "ms", cycles*times[core]["r2r"]/1e9)


if __name__ == "__main__":
    main()
