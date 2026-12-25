#!/usr/bin/env python3
"""Validate single-active throughput and the last-hart tail against the Chapter 19 streams."""
import argparse
from concurrent.futures import ThreadPoolExecutor, as_completed
import csv
from hashlib import sha256
from pathlib import Path
import subprocess


def check(ok, why):
    if not ok:
        raise ValueError(why)


def jobs(rows):
    # One active hart is the affected case. Exercise contention and a
    # shrinking active mask separately with identical jobs on each machine.
    for opt in ("o1", "o3"):
        programs = [r["program"] for r in rows.values() if r["build"] == opt]
        for name in programs:
            yield (opt, "single", (name,))
        for n in (2, 4):
            yield (opt, "copies", ("coremark",) * n)
            mix = ("coremark", "dhrystone", "statemate", "nettle-aes")
            for i in range(0, len(mix), n):
                yield (opt, f"batch{i}", mix[i:i+n])


def read_stats(path):
    return [dict(p.split("=", 1) for p in line.split()) for line in path.read_text().splitlines()]


def run(args, rows, job):
    opt, kind, names = job
    n = len(names)
    refs = [rows[opt, p] for p in names]
    key = f"{args.mode}{n}-{opt}-{kind}-" + "-".join(names)
    sim = args.build / f"{args.mode}{n}_sim"
    out = args.out / key
    out.mkdir(parents=True, exist_ok=True)
    cmd = [str(sim), "--out", str(out), "--max-cycles", str(sum(int(r["limit"]) for r in refs))]
    for r in refs:
        image = args.images / opt / (r["program"] + ".bin")
        check(sha256(image.read_bytes()).hexdigest() == r["image_sha256"], image)
        cmd.extend(("--bin", str(image), "--tohost", r["tohost"]))
    metadata = out / "source.sha256"
    digest = sha256(sim.read_bytes()).hexdigest()
    path = out / "stats.txt"
    if args.archive and opt == "o1" and kind in {"single", "copies"}:
        check(args.mode == "simul", "Only the original control has archived results")
        folder = args.archive / f"copies-{names[0]}-{n}"
        import json
        old = json.loads((folder / "result.json").read_text())
        check(old["simulator"] == digest, f"Different archived simulator in {folder}")
        path = folder / "stats.txt"
    elif args.resume and metadata.exists():
        check(metadata.read_text().strip() == digest, f"Changed simulator in {out}")
    else:
        check(not metadata.exists(), "Use --resume or a fresh directory")
        subprocess.run(cmd, check=True)
        metadata.write_text(digest + "\n")
    total, *harts = read_stats(path)
    cycles = int(total["cycles"])
    check(len(harts) == n and max(int(r["cycles"]) for r in harts) == cycles, key)
    for field in ("issued", "retired"):
        check(sum(int(r[field]) for r in harts) == int(total[field]) <= 4 * cycles, key)
    result = []
    for h, (r, ref) in enumerate(zip(harts, refs, strict=True)):
        check(int(r["hart"]) == h and r["trace"] == ref["trace_sha256"] and
              r["result"] == ref["expected"] and r["retired"] == ref["retired"]
              and not int(r["waits"]), f"Stream mismatch {key}/{h}")
        if n == 1 and args.mode == "simul":
            check(r["cycles"] == ref["cycles"], f"Different D7 schedule {key}")
        result.append(dict(mode=args.mode, build=opt, kind=kind, n=n, program=names[h],
                           image_sha256=ref["image_sha256"], makespan=cycles,
                           mixed=total["mixed"], contested=total["contested"], **r))
    print("PASS", key, cycles, flush=True)
    return result


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--mode", choices=("simul", "solo"), required=True)
    for name in ("build", "images", "reference", "out"):
        p.add_argument("--" + name, type=Path, required=True)
    p.add_argument("--resume", action="store_true")
    p.add_argument("--archive", type=Path, help="original SimulNyte copies results")
    p.add_argument("--jobs", type=int, default=2)
    p.add_argument("--only", choices=("single", "shared", "all"), default="all")
    args = p.parse_args()
    with args.reference.open() as f:
        source = [r for r in csv.DictReader(f) if r["build"] in ("o1", "o3")]
    rows = {(r["build"], r["program"]): r for r in source}
    a, b = ({p for opt, p in rows if opt == o} for o in ("o1", "o3"))
    check(len(rows) == len(source) == 43 and len(a) == 22 and a - {"rv32i_bench"} == b,
          "Need the complete original and rebuilt cohorts")
    work = [j for j in jobs(rows) if args.only == "all" or (args.only == "single") == (j[1] == "single")]
    def weight(job):
        return sum(int(rows[job[0], name]["cycles"]) for name in job[2])
    output = []
    with ThreadPoolExecutor(max_workers=args.jobs) as pool:
        futures = [pool.submit(run, args, rows, j) for j in sorted(work, key=weight, reverse=True)]
        for f in as_completed(futures):
            output.extend(f.result())
    with (args.out / f"{args.mode}-{args.only}.csv").open("w", newline="") as f:
        writer = csv.DictWriter(f, fieldnames=output[0], lineterminator="\n")
        writer.writeheader()
        writer.writerows(sorted(output, key=lambda r:
            (r["n"], r["build"], r["kind"], r["program"], r["hart"])))


if __name__ == "__main__":
    main()
