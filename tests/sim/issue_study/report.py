"""Derive comparable per-image and summary metrics from validated runs."""
import csv
import json
from pathlib import Path
import re
from statistics import geometric_mean

out = Path(__file__).resolve().parent.parent / "build/study"
manifest = json.loads((out / "manifest.json").read_text())
results = json.loads((out / "measurements.json").read_text())
book = json.loads((out / "gshare.json").read_text())
textbook = ["dhrystone", "coremark", "rv32i_bench"]
embench = sorted(set(results) - set(textbook))
if len(embench) != 19 or results.keys() != manifest.keys() or results.keys() != book.keys():
    raise ValueError("Rerun all 22 images")
widths = ["1", "2", "3", "4"]
rows = []
for width in widths:
    synth = out / f"synth{width}"
    area = float(re.search(r"Chip area for module .*: ([\d.]+)", (synth / "map.log").read_text())[1])
    timing = (synth / "sta.log").read_text()
    arrival = float(re.search(r"([\d.]+) +data arrival time", timing)[1])
    period = 10 - float(re.search(r"worst slack ([-\d.]+)", timing)[1])
    for name in textbook + embench:
        r = results[name][width]
        if r["retired"] != manifest[name]["retired"] or r["result"] != manifest[name]["expected"]:
            raise ValueError(f"Stale reference for {name}")
        ipc = r["retired"] / r["cycles"]
        rows.append(dict(name=name, width=width, sha256=manifest[name]["sha256"], **r,
                         ipc=ipc, cpi=1/ipc, utilization=ipc/int(width), area=area,
                         arrival_ns=arrival, setup_ns=period, estimated_gips=ipc/period))
    print("Width", width, "area", area, "arrival", arrival, "setup", round(period, 4))
    for label, names in [("all", results), ("Embench", embench)]:
        sample = [r for r in rows if r["width"] == width and r["name"] in names]
        print(label, *[f"{metric}={geometric_mean(r[metric] for r in sample):.5f}"
                        for metric in ("ipc", "cpi", "utilization", "estimated_gips")])

with (out / "widths.csv").open("w", newline="") as stream:
    writer = csv.DictWriter(stream, fieldnames=list(rows[0]))
    writer.writeheader()
    writer.writerows(rows)

print("Program | retired | cycles at widths 1 / 2 / 3 / 4")
for name in textbook + embench:
    print(name, manifest[name]["retired"], *(results[name][w]["cycles"] for w in widths), sep=" | ")


def cache_cpis(r):
    l1 = r["imiss"] + r["dmiss"]
    penalties = [0, 100*l1] + [10*l1 + 100*r[k] for k in ("l64", "l128", "l256")]
    return [(r["cycles"] + extra) / r["retired"] for extra in penalties]


print("Gshare cache replay | ideal | L1 | +64 | +128 | +256")
for name in textbook + embench:
    print(name, *(f"{c:.4f}" for c in cache_cpis(book[name])), sep=" | ")
print("Embench", *(f"{geometric_mean(c):.4f}" for c in zip(*(cache_cpis(book[name]) for name in embench))))
