"""Check a separate FIR call interval with the original product-study checker."""
import argparse
import csv
from pathlib import Path
import re
import subprocess
import sys

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "d7mul"))
from run import kernel, require, sha


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("manifest", type=Path)
    p.add_argument("images", type=Path)
    p.add_argument("output", type=Path)
    p.add_argument("simulators", type=Path, nargs="+")
    args = p.parse_args()
    with args.manifest.open() as f:
        cases = [r for r in csv.DictReader(f) if r["name"] == "fir"]
    require(len(cases) == 2 and {r["opt"] for r in cases} == {"o1","o3"}, "FIR cohort")
    rows = []
    for case in cases:
        src = args.images / case["opt"] / "fir/z"
        image = src / "code.bin"
        require(sha(image) == case["sha256"], "wrong FIR image")
        for sim in args.simulators:
            out = args.output / sim.name / case["opt"]
            out.mkdir(parents=True, exist_ok=True)
            trace, raw, log = out / "retirements", out / "rtl.raw", out / "rtl.log"
            with raw.open("wb") as output:
                subprocess.run([sim.resolve(), "--bin", image, "--tohost", case["tohost"],
                                "--max-cycles", case["limit"], "--trace", trace, "--log", log],
                               stdout=output, check=True)
            fields = dict(re.findall(r"(\w+)=(\d+)", log.read_text()))
            require(sha(raw) == case["trace_sha256"] and fields["result"] == case["expected"]
                    and fields["retired"] == case["retired"], "wrong FIR output or stream")
            checked = kernel(src, trace, raw)
            for field in ["kernel_retired","kernel_mul","kernel_branches","verified_outputs"]:
                require(checked[field] == int(case[field]), f"FIR mismatch on {field}")
            rows.append(dict(core=sim.name, opt=case["opt"], image=sha(image), trace=sha(raw),
                             cycles=fields["cycles"], **checked))
    with (args.output / "fir.csv").open("w") as f:
        w = csv.DictWriter(f, list(rows[0]), lineterminator="\n")
        w.writeheader()
        w.writerows(rows)


if __name__ == "__main__":
    main()
