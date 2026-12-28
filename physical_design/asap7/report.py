"""Verify the mapped reports before tabulating delays in ps and area in um^2."""
import argparse
import csv
from hashlib import sha256
import json
from math import isclose, prod
from pathlib import Path
import re
import sys

from library import VIEWS

SCALARS = "fe nofwd pipe btfn gshare".split()
CORES = ("issue1 issue2 issue3 issue4 reorder specu pair32 quad32 quad64 "
         "deep unified early combined").split()
CLASSES = "r2r inputs outputs through".split()
SUBSETS = "memory control rename issue writeback".split()


def require(ok, msg):
    if not ok:
        raise ValueError(msg)


def areas(lib, lef, view="core"):
    data = lib.read_bytes()
    _, count, expected = VIEWS[view]
    require(sha256(data).hexdigest() == expected, f"Unexpected TT library for {view}")
    area = {k: float(v) for k, v in re.findall(
        r'^  cell \((\w+)\) \{\s+area\s*:\s*([\d.]+)', data.decode(), re.M)}
    require(len(area) == count, "Incomplete cell areas")
    if lef:
        sizes = {k: float(w) * float(h) for k, w, h in re.findall(
            r'^MACRO (\w+)\s+.*?  SIZE ([\d.]+) BY ([\d.]+) ;', lef.read_text(), re.M | re.S)}
        for k, a in area.items():
            require(isclose(sizes[k], a), f"LEF dimensions disagree for {k}")
    return area


def ipc(study, cores=CORES):
    load = lambda name: json.loads((study / (name + '.json')).read_text())
    manifest, widths = load('manifest'), load('measurements')
    require(len(manifest) == 22 and
            sum(x['retired'] for x in manifest.values()) == 236802283,
            "Unexpected Chapter 19 suite")
    result = {}
    for name in cores:
        runs = ({k: r[name[-1]] for k, r in widths.items()}
                if name.startswith("issue") else load(name))
        require(runs.keys() == manifest.keys(), f"Missing cases for {name}")
        if name == "staged":
            require(runs == {k: w["1"] for k, w in widths.items()},
                    "Staging changed width-one counters or retirement")
        if name == "retimed":
            require(runs == load("deep"), "Retiming changed DeepNyte counters or retirement")
        if name == "balanced":
            require(runs == load("combined"), "Balanced counters or traces differ from combined")
        for k, r in runs.items():
            require(r["result"] == manifest[k]["expected"] and
                    r["retired"] == manifest[k]["retired"] and
                    r["trace"] == widths[k]["1"]["trace"] and r["cycles"] > 0,
                    f"Validation failed for {name}/{k}")
        result[name] = prod(r["retired"] / r["cycles"] for r in runs.values()) ** (1/22)
    return result


# Keep this output selector in sync with the memory group in mapped.tcl.
MEMORY_OUTPUT = r"^io_(dmem_|imem_|mem_|memAddr|memWrite|memMask|memValid|memMisaligned|if_pc_|fetchPc)"


def check_no_memory_outputs(folder):
    """OpenSTA omits memory.rpt when no output matches the memory group."""
    inventory = re.findall(r"^Inventory \d+ registers \d+ data_inputs (\d+) outputs$",
                           (folder / "sta.log").read_text(), re.M)
    require(len(inventory) == 1, f"Missing or ambiguous output inventory at {folder}")
    sdc = (folder / "constraints.sdc").read_text()
    lines = re.findall(r"^set_output_delay .*", sdc, re.M)
    outputs = re.findall(r"^set_output_delay .*\[get_ports \{(\w+(?:\[\d+\])?)\}\]$", sdc, re.M)
    require(len(set(outputs)) == len(lines) == int(inventory[0]) > 0,
            f"Cannot verify output inventory at {folder}")
    require(not any(re.match(MEMORY_OUTPUT, pin) for pin in outputs),
            f"Missing memory timing report at {folder}")


def timing(folder, name, regs):
    path = folder / (name + ".rpt")
    if name == "memory" and not path.exists():
        check_no_memory_outputs(folder)
        return {}
    if name in SUBSETS[1:] and not (folder / (name + ".cells")).read_text().strip():
        return {}
    text = path.read_text()
    if "No paths found" in text:
        require(name not in ["r2r", "overall", "hold"], f"No path in {path}")
        return {}
    start, end = re.findall(r'^(?:Startpoint|Endpoint): (\S+)', text, re.M)
    slack, = re.findall(r'([-\d.]+)\s+slack \(', text)
    if name in ["r2r", "hold"] + SUBSETS[1:]:
        require(start in regs and end in regs, f"Unknown register in {path}")
    value = float(slack) if name == "hold" else 1000 - float(slack)
    return {name: round(value, 4), name + '_from': regs.get(start, start),
            name + '_to': regs.get(end, end)}


def row(folder, area, rates):
    read = lambda name: (folder / name).read_text()
    log = read("sta.log")
    require("Analysis complete" in log and not read("setup.rpt").strip(),
            f"Incomplete or unconstrained design in {folder}")
    regs, counts = json.loads(read("registers.json")), json.loads(read("cells.json"))
    require(len(regs) == int(re.search(r'Inventory (\d+) registers', log)[1]),
            f"Register inventory mismatch at {folder}")
    require(not any(c.startswith(('FAx', 'HAx')) for c in counts),
            "Inspect output-origin arcs before using half/full adders")
    footprint = sum(area[k] * count for k, count in counts.items())
    stat = re.findall(r'Chip area for module .*?:\s+([\d.]+)', read("map.log"))[-1]
    require(isclose(footprint, float(stat), abs_tol=1e-6), f"Area mismatch in {folder}")
    r = dict(name=folder.name, cells=sum(counts.values()), flops=len(regs),
             um2=round(footprint, 6), electrical=read("violations.rpt").count("(VIOLATED)"))
    for category in ["overall", "hold"] + CLASSES + SUBSETS:
        r.update(timing(folder, category, regs))
    require(r["overall"] == max(r.get(k, 0) for k in CLASSES),
            f"Inconsistent worst path across classes at {folder}")
    r["proxy_MHz"] = round(1e6 / r["overall"], 3)
    if folder.name in rates:
        rate = rates[folder.name]
        r.update(ipc=round(rate, 6), proxy_MIPS=round(rate * 1e6 / r["overall"], 3))
    return r


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("directory", type=Path)
    parser.add_argument("liberty", type=Path)
    parser.add_argument("--view", choices=VIEWS, default="core",
                        help="require the exact digest of this library view")
    parser.add_argument("--lef", type=Path)
    parser.add_argument("--study", type=Path, help="verified tests/sim/build/study")
    parser.add_argument("--balanced", action="store_true",
                        help="include the register-read recovery experiment")
    parser.add_argument("--retimed", action="store_true",
                        help="include the registered DeepNyte write-port experiment")
    parser.add_argument("--staged", action="store_true",
                        help="include the staged width-one datapath")
    parser.add_argument("--cycle", action="store_true", help="include partitioned scalar")
    parser.add_argument("--drain", action="store_true", help="include registered DeepNyte recovery")
    parser.add_argument("--trials", action="store_true", help="include the eight intermediate cycle-budget experiments")
    args = parser.parse_args()
    cores = CORES + (["balanced"] if args.balanced else [])
    if args.retimed:
        cores.append("retimed")
    if args.staged:
        cores.append("staged")
    if args.cycle:
        cores.append("cycle")
    if args.drain:
        cores.append("drain")
    if args.trials:
        cores.extend("cycle1 cycle2 drain1 drain2 drain3 drain4 drain5 drain6".split())
    area = areas(args.liberty, args.lef, args.view)
    rates = ipc(args.study, cores) if args.study else {}
    rows = [row(args.directory / name, area, rates) for name in SCALARS + cores]
    output = csv.DictWriter(sys.stdout, fieldnames=list(dict.fromkeys(k for r in rows for k in r)))
    output.writeheader()
    output.writerows(rows)
