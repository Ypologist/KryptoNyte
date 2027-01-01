"""Capture a cold on/off pair, or check existing receipts without rerunning."""
from argparse import ArgumentParser
from pathlib import Path
import csv
import os
import subprocess
import sys

from audit import digest, pair


def run(sim, image, out, policy):
    out.mkdir(parents=True, exist_ok=False)
    sources = (sim, image / "kernel.elf", image / "reference")
    inputs = {name: digest(name) for name in sources}
    (out / "inputs").write_text("".join(f"{h}  {name}\n" for name, h in inputs.items()))
    options = dict(AHEAD=0, BRANCHES=160, BROOK=0, FOLD=3, GROVE=1, LATE=1, LOADS=96,
                   RELAY=policy, RESERVE=160, STORES=64, TIDE=0, WEAVE=1, WINDOW=160,
                   PREFER_ERROR=1)
    env = {k: v for k, v in os.environ.items() if not k.startswith(("TERRACE_", "SUMMIT_"))}
    with (out / "config").open("x") as f:
        print(sim, file=f)
        for key, value in options.items():
            env["SUMMIT_" + key] = str(value)
            print(f"SUMMIT_{key}={value}", file=f)
    with (out / "rtl.log").open("xb") as f:
        subprocess.run([sim, "--elf", sources[1], "--wait", "0", "--cycles", "25000000",
                        "--trace", "retire.trace", "--spike", sources[2]],
                       cwd=out, env=env, stdout=f, stderr=subprocess.STDOUT, check=True)
    for name, original in inputs.items():
        if digest(name) != original:
            raise ValueError(f"changed input {name}")
    with (out / "receipt").open("x") as f:
        for name in ("inputs", "config", "rtl.log", "retire.trace"):
            print(f"{digest(out/name)}  {name}", file=f)
    (out / "pass.rc").write_text("0\n")


def main():
    ap = ArgumentParser(description=__doc__)
    ap.add_argument("image", type=Path, help="prepared directory with kernel.elf and reference")
    ap.add_argument("out", type=Path, help="new directory, or an existing pair with --check")
    mode = ap.add_mutually_exclusive_group(required=True)
    mode.add_argument("--check", action="store_true")
    mode.add_argument("--sim", type=Path, help="Cairn10 terrace-metered executable")
    args = ap.parse_args()
    image, out = args.image.resolve(), args.out.resolve()
    if args.sim:
        out.mkdir(parents=True, exist_ok=False)
        subprocess.run(["sha256sum", "--quiet", "-c", "prepared.sha"], cwd=image, check=True)
        for p in (0, 1):
            run(args.sim.resolve(), image, out / str(p), p)
    rows = pair(image.name, image, out)
    writer = csv.DictWriter(sys.stdout, fieldnames=list(rows[0]), lineterminator="\n")
    writer.writeheader()
    writer.writerows(rows)


if __name__ == "__main__":
    main()
