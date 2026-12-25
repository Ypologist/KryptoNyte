"""Match a new four-lane result with the original Flow64 product streams."""
import argparse
import csv
from pathlib import Path

from products import CASES


def load(path):
    with path.open() as f:
        rows = list(csv.DictReader(f))
    if len(rows) != len(CASES) or set(r["name"] for r in rows) != set(CASES):
        raise ValueError(f"{path}: incomplete product study")
    return {r["name"]: r for r in rows}


def compare(original, trial):
    for case in CASES:
        before, after = original[case], trial[case]
        for key in ("image_sha256", "trace_sha256", "program_retired", "units",
                    "kernel_retired", "products", "checked_outputs"):
            if before[key] != after[key]:
                raise ValueError(f"{case}: changed {key}")
        if case in ("mul", "halves"):
            if (int(after["grant4"]) != 1024 or int(after["longest_peak_run"]) < 1022
                    or int(after["retirement_span"]) > 1025):
                raise ValueError(f"{case}: lost sustained four-product throughput")
        if case in ("recurrence", "mul-add"):
            expected = "5*4095" if case == "recurrence" else "1*2047 5*2048"
            if after["adjacent_grant_gaps"] != expected:
                raise ValueError(f"{case}: incorrect dependent grant intervals")
        if case.startswith("fir-"):
            if int(after["checked_outputs"]) != 1024 or int(after["products"]) != 4096:
                raise ValueError(f"{case}: incomplete FIR")
            if int(after["retirement_span"]) >= int(before["retirement_span"]):
                raise ValueError(f"{case}: no improvement over Flow64 in retirement clocks")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("flow64", type=Path, help="Flow64 products.csv")
    parser.add_argument("candidate", type=Path, nargs="+", help="cumulative products.csv")
    args = parser.parse_args()
    original = load(args.flow64)
    for path in args.candidate:
        compare(original, load(path))
        print(f"{path}: correct product streams, recurrence and FIR clock counts")
