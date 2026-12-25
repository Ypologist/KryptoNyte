"""Measure immediate-training opportunities from the 43 frozen RV32I streams."""
import argparse
import csv
import hashlib
from pathlib import Path
import subprocess

from retirement import require


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for key in ("scanner", "reference", "streams", "out"):
        parser.add_argument("--" + key, type=Path, required=True)
    args = parser.parse_args()
    with args.reference.open() as f:
        cases = [r for r in csv.DictReader(f) if r["build"] in ("o1", "o3")]
    require(len({(r["build"], r["program"]) for r in cases}) == len(cases) == 43, "cohorts")
    results = []
    for r in sorted(cases, key=lambda x: (x["build"], int(x["retired"]))):
        path = args.streams / r["build"] / r["program"] / "retire.raw"
        with path.open("rb") as f:
            require(hashlib.file_digest(f, "sha256").hexdigest() == r["trace_sha256"], path)
        raw = subprocess.check_output([args.scanner, path], text=True).strip().split(",")
        require(len(raw) == 11 and raw[0] == r["retired"], path)
        results.append([r["build"], r["program"], *raw])
    with args.out.open("w") as f:
        w = csv.writer(f, lineterminator="\n")
        w.writerow(["build", "program", "retired", "transitions", "exits",
                    *(k + str(n) for n in (16, 32, 64, 128) for k in ("hit", "waste"))])
        w.writerows(results)


if __name__ == "__main__":
    main()
