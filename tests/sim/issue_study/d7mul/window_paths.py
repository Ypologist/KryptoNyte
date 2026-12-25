"""Apply the existing last-stage probe to both LaneMultiplier instance names."""
import argparse
import csv
import json
import os
from pathlib import Path
import re
import subprocess
import sys

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parents[3] / "physical_design/asap7"))
from budget import extract  # noqa: E402


def select(core, root, directory):
    mapped = (root / "mapped" / core).resolve()
    regs = json.loads((mapped / "registers.json").read_text())
    prefix = "lowOrHigh_unit" if core in ("muladd","pair64") else "value_data_unit"
    directory.mkdir(parents=True, exist_ok=True)
    for stage in ("chunks", "carry", "high"):
        pattern = re.compile(rf"({prefix}(?:_[123])?)\.{stage}")
        cells = [c for c,v in regs.items() if pattern.match(v)]
        if len({regs[c].split(".")[0] for c in cells}) != 4:
            raise ValueError(f"expected four {stage} sources on {core}")
        (directory / f"products-{stage}.cells").write_text(" ".join(cells))
    results = (root / "budgets/results.cells").read_text()
    (directory / "results.cells").write_text(results)
    with (directory / "select.log").open("w") as f:
        subprocess.run(["sta", "-threads", "2", "-no_init", "-exit", HERE/"product_path.tcl"],
                       cwd=directory, env=dict(os.environ,design=str(mapped)),
                       stdout=f, stderr=subprocess.STDOUT, check=True)
    data = extract(directory/"select.rpt", regs)
    if not data[0].startswith(prefix) or not data[1].startswith("results"):
        raise ValueError(f"unexpected product path on {core}")
    return [core, *data]


if __name__ == "__main__":
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("out", type=Path)
    cores = ["mulflow","flow64","muladd","pair64"]
    for name in cores:
        p.add_argument(name, type=Path)
    args = p.parse_args()
    records = [select(c, getattr(args,c), args.out/c) for c in cores]
    with (args.out/"select.csv").open("w", newline="") as f:
        w = csv.writer(f, lineterminator="\n")
        w.writerow(("design launch capture levels max_fanout buffers buffer_ps slow_cell "
                    "slow_ps slow_fanout cq_ps comb_ps setup_ps period_ps excess_ps").split())
        w.writerows(records)
