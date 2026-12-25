"""Audit the matched maps, stage reports and optional activity pilots."""
from collections import Counter
import csv
import hashlib
import json
from math import isclose
from pathlib import Path
import re
import sys

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import budget
import report

HARTS = (1, 2, 4)
RTL = {
    "drain": "32d11c9175b562cf905c74af4c0aebe39b6d4fc930e64c5f4619980e46f0a1d0",
    "simul1": "17844d89d390d1ec6af03d7d2222b2bb4a87f170084081ae06142f9ca24a7fbb",
    "simul2": "a2071ca360d5bb53e314198f98ac62b44540360b91c6260845a4e92f3149e06a",
    "simul4": "b7c4ef287bedf0557b9d94f5284c21f56c316dd8ce2132c2a9af0d463d9f00e1",
}


def sha(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def check_sdc(path, period, inputs, outputs):
    commands = Counter(line.split(" [", 1)[0] for line in path.read_text().splitlines()
                       if line and not line.startswith(("#", "current_design ")))
    expected = {f"create_clock -name clk -period {period}.0000": 1,
                "set_input_delay 0.0000 -clock": inputs, "set_input_transition 50.0000": inputs,
                "set_output_delay 0.0000 -clock": outputs, "set_load -pin_load 2.0000": outputs}
    if commands != expected:
        raise ValueError(f"Unexpected clock, exception or port constraint: {path}")


def maps(args):
    area = report.areas(args.liberty, args.lef)
    clocks, stages = {}, []
    for key, signature in RTL.items():
        folder = args.d7 if key == "drain" else args.mapped / key
        if folder.name != key or sha(folder / "rtl.sha256") != signature:
            raise ValueError(f"Wrong elaboration {folder}")
        netlist = sha(folder / "netlist.v")
        if netlist != (folder / "netlist.sha256").read_text().split()[0]:
            raise ValueError(f"Changed netlist at {folder}")
        row = report.row(folder, area, {})
        log = (folder / "sta.log").read_text()
        inputs, outputs = map(int, re.search(r"Inventory \d+ registers (\d+) data_inputs (\d+) outputs", log).groups())
        if " time 1ps" not in log or " capacitance 1fF" not in log:
            raise ValueError(f"Wrong STA units in {folder}")
        check_sdc(folder / "constraints.sdc", 1000, inputs, outputs)
        columns = ("name cells flops um2 r2r r2r_from r2r_to overall overall_from overall_to "
                   "memory inputs outputs through electrical hold").split()
        clocks[key] = dict({k: row[k] for k in columns}, r2r_MHz=1e6/row["r2r"],
                           all_MHz=1e6/row["overall"], input_pins=inputs, output_pins=outputs,
                           rtl_sha256=signature, netlist_sha256=netlist)
        if key == "drain":
            continue
        directory = args.budgets / key
        if (directory / "r2r.rpt").read_bytes() != (folder / "r2r.rpt").read_bytes():
            raise ValueError(f"Budget disagrees with unrestricted R2R in {folder}")
        registers = json.loads((folder / "registers.json").read_text())
        covered = set()
        with (directory / "budget.csv").open() as f:
            families = list(csv.DictReader(f))
        for family in families:
            group = family["group"]
            cells = (directory / f"{group}.cells").read_text().split()
            if len(set(cells) - covered) != len(cells) or len(cells) != int(family["registers"]):
                raise ValueError(f"Register coverage {key} {group}")
            covered.update(cells)
            data = budget.extract(directory / f"{group}.rpt", registers)
            if list(map(str, data)) != list(family.values())[2:]:
                raise ValueError(f"Stale stage report {key} {group}")
            stages.append(dict(name=key, **family))
        if covered != registers.keys() or max(float(f["period_ps"]) for f in families) != row["r2r"]:
            raise ValueError(f"Incomplete stage coverage in {directory}")
    return clocks, stages


def pilots(folder, results, clocks):
    rows = []
    for n in HARTS:
        key = f"simul{n}"
        for name in ("rv32i_bench", "dhrystone"):
            sample = folder / key / name
            run = results / f"copies-{name}-{n}"
            if (run / "stats.txt").read_bytes() != (sample / "sampled/stats.txt").read_bytes():
                raise ValueError(f"Capture changed benchmark {sample}")
            replay = (sample / "replay.log").read_text()
            power = (sample / "power.log").read_text()
            check_sdc(sample / "power.sdc", 2000, clocks[key]["input_pins"], clocks[key]["output_pins"])
            if ("Power complete" not in power or "Error" in power or "Power (Watts)" not in power
                    or " time 1ps" not in power or " capacitance 1fF" not in power
                    or float(re.search(r"worst slack max ([-.\d]+)", power)[1]) < 0):
                raise ValueError(f"Invalid common 2 ns run {sample}")
            total = re.search(r"^Total\s+([\de+.-]+)\s+([\de+.-]+)\s+([\de+.-]+)\s+([\de+.-]+)", power, re.M)
            internal, switching, leakage, watts = map(float, total.groups())
            if min(internal, switching, leakage) <= 0 or not isclose(
                    internal+switching+leakage, watts, rel_tol=1e-5):
                raise ValueError("Unexpected power components")
            cycles, drivers, inputs = map(int, re.search(
                r"Batch (\d+) cycles, (\d+) drivers including (\d+) non-clock inputs", power).groups())
            verified = tuple(map(int, re.search(
                r"All outputs matched on (\d+) cycles, (\d+) data drivers, (\d+) flops", replay).groups()))
            annotation = int(re.search(r"^input\s+(\d+)$", power, re.M)[1])
            with (sample / "activity.txt").open() as f:
                counts = tuple(map(int, f.readline().split()))
                lines = sum(1 for _ in f)
            unannotated = int(re.search(r"^unannotated\s+(\d+)$", power, re.M)[1])
            if (verified != (cycles, drivers, clocks[key]["flops"]) or inputs != clocks[key]["input_pins"]
                    or drivers != clocks[key]["cells"] + inputs
                    or cycles != json.loads((run / "result.json").read_text())["totals"]["cycles"]
                    or annotation != drivers or lines != drivers or counts != (cycles, drivers)):
                raise ValueError(f"Coverage or duration mismatch {sample}")
            rows.append(dict(workload=name, harts=n, cycles=cycles, period_ps=2000,
                             drivers=drivers, data_inputs=inputs, other_pins=unannotated,
                             internal_W=internal, switching_W=switching, leakage_W=leakage, total_W=watts,
                             nJ_per_job=watts*2*cycles/n, activity_sha256=sha(sample / "activity.txt")))
    return rows
