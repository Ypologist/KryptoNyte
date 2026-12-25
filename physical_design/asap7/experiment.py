#!/usr/bin/env python3
"""One mapped trial and its corresponding 22 complete RTL runs."""
import argparse
import csv
import json
import os
from pathlib import Path
import sys

import report


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("mapped", type=Path, help="map.sh output for a single design")
    parser.add_argument("study", type=Path, help="directory with the matching RTL measurements")
    parser.add_argument("--lef", type=Path, required=True)
    args = parser.parse_args()
    name = args.mapped.name
    area = report.areas(Path(os.environ["ASAP7_LIB"]), args.lef)
    ipc = report.ipc(args.study, [name])
    sta = report.row(args.mapped, area, ipc)
    runs = json.loads((args.study / (name + ".json")).read_text())
    baseline = json.loads((args.study / "measurements.json").read_text())
    for key, row in runs.items():
        for event in "trace result retired branches jumps taken loads stores".split():
            if row[event] != baseline[key]["1"][event]:
                raise ValueError(f"{key} differs from width one on {event}")
    total = sum(r["cycles"] for r in runs.values())
    ps = sta["r2r"]
    result = {k: sta[k] for k in ("name", "cells", "flops", "um2", "electrical", "r2r", "overall")}
    result.update(interface_ps=max(sta.get(k, 0) for k in ("inputs", "outputs", "through")),
                  r2r_MHz=round(1e6 / ps, 4), cycles=total,
                  gm_ipc=round(ipc[name], 6), suite_ms=round(total * ps / 1e9, 6))
    for event in "raw loadUse redirects recoveryBubbles robFull prfFull contention".split():
        if all(event in row for row in runs.values()):
            result[event] = sum(row[event] for row in runs.values())
    writer = csv.DictWriter(sys.stdout, fieldnames=result, lineterminator="\n")
    writer.writeheader()
    writer.writerow(result)


if __name__ == "__main__":
    main()
