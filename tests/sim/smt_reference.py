#!/usr/bin/env python3
"""Reference and archived-trace gate for the multi-hart issue simulator."""
import hashlib
import subprocess
import sys
from pathlib import Path

from smt_records import check, stats

WAITS = (0, 6)


def run(cmd):
    subprocess.run([str(x) for x in cmd], check=True)


def sha(path):
    h = hashlib.sha256()
    with path.open("rb") as f:
        for block in iter(lambda: f.read(65536), b""):
            h.update(block)
    return h.hexdigest()


def main():
    zmmul = sys.argv[-1] == "--zmmul"
    if zmmul:
        sys.argv.pop()
    alternate = sys.argv[-1] == "--solo-mode"
    if alternate:
        sys.argv.pop()
    if len(sys.argv) < 5 or len(sys.argv) > 6 or sys.argv[4] not in ("1", "2", "4"):
        raise ValueError("usage: smt_reference.py <suite> <build> <output> {1,2,4} [--solo] [--solo-mode] [--zmmul]")
    suite, build, output = map(Path, sys.argv[1:4])
    n = int(sys.argv[4])
    solo = len(sys.argv) == 6 and sys.argv[5] == "--solo"
    if solo:
        n = 1
    if len(sys.argv) == 6 and not solo:
        raise ValueError("only optional flag is --solo")
    name = "solo" if alternate else "simul"
    if zmmul:
        name += "z"
    sim = build / f"{name}{sys.argv[4]}_sim"
    if not sim.is_file():
        raise FileNotFoundError(sim)
    cases = sorted(suite.glob("*/src/*/dut/test.elf"))
    expected_cases = 44 if zmmul else 40
    if len(cases) != expected_cases or len(set(cases)) != expected_cases:
        raise ValueError(f"expected exactly {expected_cases} distinct dut/test.elf cases, found {len(cases)}")
    output.mkdir(parents=True, exist_ok=False)
    checked = 0
    manifest = []
    for start in range(len(cases)):
        # Rotate case ownership so simultaneous harts exercise different ELFs.
        batch = [cases[(start + h) % len(cases)] for h in range(n)]
        for wait in WAITS:
            tag = f"case{start:02d}.wait{wait}"
            dest = output / tag
            dest.mkdir(parents=True, exist_ok=True)
            run([sim, "--out", dest, "--wait-cycles", wait, *sum((["--elf", p] for p in batch), [])])
            rows = stats(dest, wait, n)
            for hart, elf in enumerate(batch):
                ref = elf.parent.parent / "ref"
                sig, trace = dest / f"h{hart}.sig", dest / f"h{hart}.trace"
                expected, log = ref / "Reference-Spike.signature", ref / "spike.log"
                for evidence in (sig, trace, expected, log):
                    if not evidence.is_file() or evidence.stat().st_size == 0:
                        raise FileNotFoundError(f"missing/empty evidence: {evidence}")
                if sig.read_bytes() != expected.read_bytes():
                    raise ValueError(f"signature mismatch: {sig} vs {expected}")
                check(dest, hart, rows[hart], log, elf)
                # Baseline D7 also matches cycle and lane. Solo changes
                # timing, so compare the complete Spike records above.
                if solo and not alternate and not zmmul:
                    archived_dir = elf.parent.parent
                    archived = archived_dir / "dut" / ("retirement.trace" if wait == 0 else "wait.trace")
                    if trace.read_bytes() != archived.read_bytes():
                        raise ValueError(f"archived trace mismatch: {trace} vs {archived}")
                checked += 1
                manifest.append(f"{wait} h{hart} {elf.parent.parent.name} {sha(sig)} {sha(trace)}")
    report = output / "smt_reference.txt"
    report.write_text(f"cases={len(cases)} contexts={n} waits={len(WAITS)} verified={checked}\n" + "\n".join(manifest) + "\n")
    print(f"Verified {len(cases)} programs x {n} contexts x {len(WAITS)} waits ({checked} hart-runs); {report}")


if __name__ == "__main__":
    try:
        main()
    except (OSError, ValueError, subprocess.CalledProcessError) as exc:
        print(f"smt_reference: {exc}", file=sys.stderr)
        sys.exit(1)
