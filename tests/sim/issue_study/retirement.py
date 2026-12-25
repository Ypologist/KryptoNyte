"""Check each D7 retirement experiment against the frozen Chapter 19 ILP streams."""
import argparse
from concurrent.futures import ThreadPoolExecutor, as_completed
import csv
from hashlib import sha256
import os
from pathlib import Path
import re
import subprocess
import tempfile


def require(cond, what):
    if not cond:
        raise ValueError(what)


def measure(row, args):
    build, name = row["build"], row["program"]
    image = args.images / build / (name + ".bin")
    if not image.is_file():
        # The public Chapter 19 replay keeps each program in a subdirectory.
        image = args.images / build / name / "code.bin"
    log = args.out / (build + "-" + name + ".log")
    digest = sha256(image.read_bytes()).hexdigest()
    require(digest == row["image_sha256"], image)
    trace = sha256()
    cmd = [args.sim, "--bin", image, "--tohost", row["tohost"],
           "--max-cycles", row["limit"], "--log", log]
    env = dict(os.environ, D7_CALL_COUNTS="1")
    if args.probe_o1:
        probe = log.with_suffix(".probe")
        probe.unlink(missing_ok=True)  # Never reuse another simulation's counters.
        env["PROBE"] = str(probe)
    with tempfile.TemporaryFile() as f:
        subprocess.run(cmd, stdout=f, check=True, env=env)
        require(f.tell() == 28 * int(row["retired"]), f"record count in {log}")
        f.seek(0)
        for chunk in iter(lambda: f.read(1024 * 1024), b""):
            trace.update(chunk)
    require(trace.hexdigest() == row["trace_sha256"], f"commit mismatch in {image}")
    stats = {k: int(v) for k, v in re.findall(r"(\w+)=(-?\d+)", log.read_text())}
    require(stats["result"] == int(row["expected"]) and stats["retired"] == int(row["retired"]), log)
    groups = [stats[f"group{i}"] for i in range(5)]
    require(sum(groups) == stats["cycles"] and
            sum(i * n for i, n in enumerate(groups)) == stats["retired"], log)
    if args.sim.name == "drain_sim":
        require(all(stats[k] == int(row[k]) for k in stats.keys() & row.keys()), log)
    if args.probe_o1:
        require(probe.is_file(), "Pass --sim W/bin/probe built with retirement_probe.sh")
        extra = dict(line.split("=") for line in probe.read_text().splitlines())
        require(sum(int(extra[f"idle{i}"]) for i in range(6)) == stats["group0"], log)
        require(sum(int(extra[f"issue{i}"]) for i in range(5)) == stats["cycles"], log)
        require(not stats.keys() & extra.keys(), log)
        stats.update(extra)
    return dict(build=build, program=name, image_sha256=digest, trace_sha256=trace.hexdigest(),
                **stats)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("images", "reference", "sim", "out"):
        parser.add_argument("--" + name, type=Path, required=True)
    parser.add_argument("--jobs", type=int, default=2)
    modes = parser.add_mutually_exclusive_group()
    modes.add_argument("--probe-all", action="store_true",
                       help="capture the same observer on all 43 matched images")
    modes.add_argument("--probe-o1", action="store_true",
                        help="use the Chapter 19 observer binary to classify the 22 original runs")
    args = parser.parse_args()
    args.out.mkdir(parents=True, exist_ok=True)
    with args.reference.open() as f:
        rows = [r for r in csv.DictReader(f) if r["build"] in {"o1", "o3"}]
    programs = {b: {r["program"] for r in rows if r["build"] == b} for b in ("o1", "o3")}
    require(len({(r["build"], r["program"]) for r in rows}) == len(rows), "Duplicate run")
    require(len(rows) == 43 and len(programs["o1"]) == 22 and
            programs["o1"] - {"rv32i_bench"} == programs["o3"], "Wrong comparison cohorts")
    if args.probe_o1:
        rows = [r for r in rows if r["build"] == "o1"]
    args.probe_o1 = args.probe_o1 or args.probe_all
    results = []
    with ThreadPoolExecutor(max_workers=args.jobs) as executor:
        tasks = [executor.submit(measure, row, args)
                 for row in sorted(rows, key=lambda r: -int(r["cycles"]))]
        for future in as_completed(tasks):
            r = future.result()
            print("PASS", r["build"], r["program"], r["cycles"], r["retired"], flush=True)
            results.append(r)
    with (args.out / "runs.csv").open("w", newline="") as f:
        writer = csv.DictWriter(f, fieldnames=results[0], lineterminator="\n")
        writer.writeheader()
        writer.writerows(sorted(results, key=lambda r: (r["build"], r["program"])))


if __name__ == "__main__":
    main()
