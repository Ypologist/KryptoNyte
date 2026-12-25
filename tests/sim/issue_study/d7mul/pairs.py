"""Profile the original Zmmul streams before considering a compound issue rule."""
import argparse
import csv
import io
import json
from pathlib import Path
import subprocess

from build import require, sha
from products import CASES
from summary import write


def profile(exe, raw, skip, n, digest):
    require(sha(raw) == digest and raw.stat().st_size >= 28 * (skip+n), raw)
    text = subprocess.check_output([exe, raw, str(skip), str(n)], text=True)
    return next(csv.DictReader(io.StringIO(text)))


def main():
    p = argparse.ArgumentParser(description=__doc__)
    for k in ("exe", "shared", "products", "out"):
        p.add_argument(k, type=Path)
    args = p.parse_args()
    cases = sorted(args.shared.glob("*/*/z/verified.json"))
    require(len(cases) == 45, "expected 42 products, two FIR and one archive")
    rows = []
    for receipt in cases:
        data = json.loads(receipt.read_text())
        folder, name = receipt.parent, data["name"]
        raw, digest = folder / "rtl.raw", data["trace_sha256"]
        n = data["retired"]
        require(raw.stat().st_size == 28*n, raw)
        opts = dict(opt=data["opt"], name=name, trace=digest)
        m = profile(args.exe, raw, 0, n, digest)
        require(int(m["mul"]) == data["hw_mul"], name)
        rows.append(dict(**opts, scope="program", **m))
        if name == "fir":
            start, end = data["kernel_start_exclusive"], data["kernel_end"]
            with (folder / "retirements").open() as stream:
                next(stream)
                edges = [int(line.split()[0]) for line in stream]
            skip = sum(t <= start for t in edges)
            count = sum(start < t <= end for t in edges)
            require(count == data["kernel_retired"], name)
            m = profile(args.exe, raw, skip, count, digest)
            require(int(m["mul"]) == 4096, "FIR product count")
            rows.append(dict(**opts, scope="kernel", **m))
    with (args.products / "products.csv").open() as f:
        micros = list(csv.DictReader(f))
    require([r["name"] for r in micros] == list(CASES), "diagnostic cohort")
    for r in micros:
        name, digest = r["name"], r["trace_sha256"]
        skip = 16 if name.startswith("fir") else 4
        raw = args.products / name / "rtl.raw"
        m = profile(args.exe, raw, skip, int(r["kernel_retired"]), digest)
        rows.append(dict(opt="assembly", name=name, scope="kernel", trace=digest, **m))
    write(args.out, rows)


if __name__ == "__main__":
    main()
