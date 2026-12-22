"""Require every RV32I source and nonempty, identical independent signatures."""
from pathlib import Path
import sys

suite, output = map(Path, sys.argv[1:])
expected = {p.name for p in suite.rglob("*.S")}
actual = {p.parent.parent.name: p for p in output.rglob("dut/DUT-DuoIssueNyte.signature")}
if not expected or expected != actual.keys():
    sys.exit(f"Suite mismatch, missing {expected - actual.keys()}, extra {actual.keys() - expected}")
for name, path in actual.items():
    trace = path.with_name("retirement.trace")
    with trace.open() as records:
        if records.readline().split() != ["cycle", "slot", "pc", "inst", "rd", "data"] or not records.readline():
            sys.exit(f"Missing retirement trace for {name}")
    ref = path.parent.parent / "ref/Reference-Spike.signature"
    if not path.stat().st_size or path.read_bytes() != ref.read_bytes():
        sys.exit(f"Missing or mismatched signature for {name}")
print(f"Verified {len(expected)} of {len(expected)} RV32I signatures against Spike.")
