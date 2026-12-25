"""Compare the four complete FIR program streams with independent Spike logs."""
import argparse
import json
from pathlib import Path
import subprocess
import sys

from build import ISA, require, sha

sys.path.insert(0, str(Path(__file__).resolve().parents[3] / "riscof"))
from issue_trace import verify  # noqa: E402


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("out", type=Path)
    parser.add_argument("--archive", action="store_true", help="include historical dsp_bench.bin")
    args = parser.parse_args()
    cases = [(opt, "fir", kind) for opt in ("o1", "o3") for kind in ISA]
    if args.archive:
        cases.append(("archive", "dsp", "z"))
    for opt, name, kind in cases:
        d = args.out / opt / name / kind
        ref = json.loads((d / "verified.json").read_text())
        require(ref["sha256"] == sha(d / "code.bin") and ref["isa"] == ISA[kind], d)
        log = d / "full.spike"
        with (d / "spike-check.txt").open("w") as f:
            subprocess.run(["spike", "--isa=" + ISA[kind] + "_zicclsm", "-m0x80000000:0x400000",
                            "--log-commits", "--log=" + str(log), "-d",
                            "--debug-cmd=" + str(d / "spike.cmd"), d / "spike.elf"],
                           stdout=f, stderr=f, check=True, timeout=90)
        count = verify(d / "retirements", log, ref["tohost"])
        require(count == ref["retired"], d)
        print("PASS", opt, name, kind, count)


if __name__ == "__main__":
    main()
