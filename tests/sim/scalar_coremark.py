#!/usr/bin/env python3
"""Replay the six book-verified single-iteration CoreMark images on a scalar +Z build."""
import argparse
import csv
from hashlib import sha256
import os
from pathlib import Path
import re
import subprocess

from smt_records import stats

BUILD = Path(__file__).resolve().parent / "build"


def digest(path):
    return sha256(path.read_bytes()).hexdigest()


def measure(core, manifest, images, output, build, control, sim_dir):
    smt = re.fullmatch(r"(simul|solo)([124])", core)
    n = int(smt[2]) if smt else 1
    program = (smt[1] + "z" + smt[2]) if smt else core + "z"
    binary = sim_dir / ((core if control else program) + "_sim")
    for baseline in (("tag",) if control else ("tag", "mulflow")):
        row, = [r for r in manifest if r["core"] == baseline and r["build"] == build]
        arch = "rv32i" if baseline == "tag" else "rv32i_zmmul"
        image = images / f"{baseline}-{build}" / "code.bin"
        if digest(image) != row["image"]:
            raise ValueError(f"wrong image {image}")
        out = output / core / f"{baseline}-{build}"
        out.mkdir(exist_ok=True, parents=True)
        args = ["--bin", image, "--tohost", str(0x80040000)]
        cmd = [binary, "--max-cycles", "20000000"]
        retired = int(row["retired"])
        if smt:
            subprocess.run(cmd + ["--out", out] + n * args, check=True)
            harts = stats(out, 0, n)
            if any((h["trace"], h["result"], int(h["retired"])) != (row["trace"], "1", retired)
                   for h in harts):
                raise ValueError(f"SMT output or commit mismatch {out}")
            clocks = [int(h["cycles"]) for h in harts]
        else:
            log, raw = out / "rtl.log", out / "rtl.raw"
            with raw.open("wb") as stream:
                subprocess.run(cmd + args + ["--log", log], check=True, stdout=stream,
                               env=dict(os.environ, D7_CALL_COUNTS="1"))
            data = dict(re.findall(r"(\w+)=(\d+)", log.read_text()))
            if (data["result"], int(data["retired"]), digest(raw)) != ("1", retired, row["trace"]):
                raise ValueError(f"output or commit mismatch {out}")
            clocks = [int(data["cycles"])]
        yield dict(core=core, harts=n, build=build, isa=arch, retired=retired * n, cycles=max(clocks),
                   hart_cycles=" ".join(map(str, clocks)), image=row["image"], trace=row["trace"])


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("manifest", type=Path, help="chapter19/ilp/coremark.csv")
    parser.add_argument("images", type=Path, help="directory from the book's CoreMark replay")
    parser.add_argument("output", type=Path)
    parser.add_argument("core", nargs="+", help="issue1, issuecycle, reorder, tag, simul2, etc.")
    parser.add_argument("--build", choices=("o1", "o3", "runtime"), default="o1")
    parser.add_argument("--control", action="store_true", help="original RV32I hardware, software image only")
    parser.add_argument("--sim-dir", type=Path, default=BUILD)
    args = parser.parse_args()
    with args.manifest.open() as stream:
        manifest = list(csv.DictReader(stream))
    for core in args.core:
        if not re.fullmatch("[a-z0-9]+", core):
            parser.error("expected scalar build stem")
        rows = list(measure(core, manifest, args.images, args.output, args.build, args.control, args.sim_dir))
        path = args.output / core / (args.build + ".csv")
        with path.open("w", newline="") as stream:
            writer = csv.DictWriter(stream, fieldnames=rows[0])
            writer.writeheader()
            writer.writerows(rows)
        print(f"PASS {path}", flush=True)


if __name__ == "__main__":
    main()
