"""Replay verified Chapter 19 Flow32 images with a new single-hart simulator."""
import argparse
from concurrent.futures import ThreadPoolExecutor
import csv
import hashlib
import json
from pathlib import Path
import re
import subprocess


def digest(path):
    with path.open("rb") as src:
        return hashlib.file_digest(src, "sha256").hexdigest()


def run(task):
    args, sim, case = task
    key = case["opt"], case["name"]
    folder = args.images.joinpath(*key, "z")
    image = folder / "code.bin"
    if digest(image) != case["sha256"]:
        raise ValueError(f"wrong image {key}")
    dest = args.output.joinpath(sim.name, *key)
    dest.mkdir(exist_ok=True, parents=True)
    log = dest / "rtl.log"
    out = dest / "rtl.raw"
    with out.open("wb") as f:
        subprocess.run([sim.resolve(), "--bin", image, "--tohost", case["tohost"],
                        "--log", log, "--max-cycles", case["limit"]], stdout=f, check=True)
    counts = {k: int(v) for k, v in re.findall(r"(\w+)=(\d+)", log.read_text())}
    if (counts["result"] != int(case["expected"]) or counts["retired"] != int(case["retired"])
            or out.stat().st_size != 28 * counts["retired"] or digest(out) != case["trace_sha256"]):
        raise ValueError(f"{key} mismatched output, length or full retirement trace")
    # Compare to the archive independently of the CSV identity check.
    if digest(folder / "rtl.raw") != case["trace_sha256"]:
        raise ValueError(f"changed reference {key}")
    if (sum(counts[f"group{i}"] for i in range(5)) != counts["cycles"]
            or sum(i * counts[f"group{i}"] for i in range(5)) != counts["retired"]
            or counts["ramCommitted"] > min(counts["ramHit"], counts["loads"])):
        raise ValueError(f"counter inconsistency {key}")
    record = dict(core=sim.name, opt=key[0], name=key[1], image=case["sha256"],
                  trace=case["trace_sha256"], **counts)
    (dest / "checked.json").write_text(json.dumps(record, indent=2) + "\n")
    print(sim.name, *key, counts["cycles"], counts["retired"], flush=True)
    return record


if __name__ == "__main__":
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("manifest", type=Path)
    p.add_argument("images", type=Path)
    p.add_argument("output", type=Path)
    p.add_argument("simulators", type=Path, nargs="+")
    p.add_argument("-j", "--jobs", type=int, default=1)
    args = p.parse_args()
    with args.manifest.open() as f:
        rows = list(csv.DictReader(f))
    if len(rows) != 45 or len({(r["opt"], r["name"]) for r in rows}) != 45:
        raise ValueError("expected both 22-image cohorts and separate archival DSP")
    rows.sort(key=lambda r: -int(r["cycles"]))
    with ThreadPoolExecutor(max_workers=args.jobs) as pool:
        results = list(pool.map(run, [(args, sim, row) for row in rows for sim in args.simulators]))
    with (args.output / "suite.csv").open("w") as f:
        table = csv.DictWriter(f, list(results[0]), lineterminator="\n")
        table.writeheader()
        table.writerows(results)
