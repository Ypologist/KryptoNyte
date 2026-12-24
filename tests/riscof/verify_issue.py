"""Require every RV32I source and nonempty, identical independent signatures."""
from pathlib import Path
import sys
from issue_trace import tohost_address, verify

suite, output = map(Path, sys.argv[1:3])
model = sys.argv[3] if len(sys.argv) > 3 else "DuoIssueNyte"
expected = {p.relative_to(suite) for p in suite.rglob("*.S")}
actual = {p.parent.parent.relative_to(output): p for p in output.rglob(f"dut/DUT-{model}.signature")}
if not expected or expected != actual.keys():
    sys.exit(f"Suite mismatch, missing {expected - actual.keys()}, extra {actual.keys() - expected}")
for name, path in actual.items():
    trace = path.with_name("retirement.trace")
    count = verify(trace, path.parent.parent / "ref/spike.log", tohost_address(path.with_name("test.elf")))
    log = path.with_name("retirement.log").read_text()
    if f"retired={count}" not in log.split():
        sys.exit(f"Incomplete retirement trace for {name}")
    ref = path.parent.parent / "ref/Reference-Spike.signature"
    if not path.stat().st_size or path.read_bytes() != ref.read_bytes():
        sys.exit(f"Missing or mismatched signature for {name}")
print(f"Verified {len(expected)} of {len(expected)} architectural signatures and retirement traces against Spike.")
