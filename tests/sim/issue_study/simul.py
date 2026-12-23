"""Run the Chapter 19 images through one Verilated SimulNyte. Never concatenate per-hart traces."""
from concurrent.futures import ThreadPoolExecutor, as_completed
import argparse
import hashlib
import json
import os
from pathlib import Path
import subprocess

# Each ordered list is the same four jobs on all machines. Launch one,
# two or four together, with a barrier between batches.
MIXES = {
    "compute": ["aha-mont64", "crc32", "nettle-sha256", "nettle-aes"],
    "control": ["nsichneu", "huffbench", "statemate", "slre"],
    "data": ["nettle-aes", "sglib-combined", "nettle-sha256", "picojpeg"],
    "varied": ["coremark", "crc32", "nettle-aes", "nsichneu"],
}


def tasks(manifest):
    for n in (1, 2, 4):
        for name in manifest:
            yield f"copies-{name}-{n}", n, [name] * n
        for mix, names in MIXES.items():
            for start in range(0, 4, n):
                yield f"mix-{mix}-{n}-{start}", n, names[start:start+n]


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def run(item):
    key, n, names = item
    work = args.out / key
    binary = args.build / f"simul{n}_sim"
    limit = sum(manifest[name]["limit"] for name in names)
    cmd = [binary, "--max-cycles", str(limit), "--out", work]
    for name in names:
        info = manifest[name]
        image = (book if name == "rv32i_bench" else args.study) / (name + ".bin")
        if digest(image) != info["sha256"]:
            raise ValueError(f"Image mismatch for {name}")
        cmd.extend(("--bin", image, "--tohost", str(info["tohost"])))
    sha = digest(binary)
    output = work / "result.json"
    if args.verify_only and not output.is_file():
        raise ValueError(f"Missing run {key}")
    if not (args.resume or args.verify_only) or not output.exists():
        work.mkdir(exist_ok=True)
        if output.exists():
            raise ValueError(f"Existing run {key}, use a fresh directory")
        subprocess.run(cmd, check=True)
    stats = []
    for line in (work / "stats.txt").read_text().splitlines():
        stats.append({k: v if k == "trace" else int(v) for k, v in
                      (pair.split("=") for pair in line.split())})
    common, rows = stats[0], stats[1:]
    if (len(rows) != n or common["cycles"] != max(h["cycles"] for h in rows)
            or common["retired"] != sum(h["retired"] for h in rows)
            or common["issued"] != sum(h["issued"] for h in rows)
            or not 0 <= common["mixed"] <= common["cycles"]
            or not 0 <= common["contested"] <= common["cycles"]
            or common["transfers"] < n
            or common["issued"] > 4 * common["cycles"]
            or any(h["waits"] for h in rows)
            or (n == 1 and (common["mixed"] or common["contested"]
                            or any(rows[0][k] for k in ("denied", "fetchWait", "commitWait"))))):
        raise ValueError(f"{key} inconsistent totals")
    for i, (name, row) in enumerate(zip(names, rows, strict=True)):
        row["name"] = name
        ref = control[name]
        fields = ["retired", "trace", "result", "loads", "stores", "branches"]
        if n == 1:
            fields.extend(["cycles", "issued", "redirects", "robFull"])
        if (row["hart"] != i or row["result"] != manifest[name]["expected"]
                or row["retired"] != manifest[name]["retired"]
                or any(row[k] != ref[k] for k in fields)):
            raise ValueError(f"{key} hart {i} disagrees with D7 on {[k for k in fields if row[k] != ref[k]]}")
    record = dict(key=key, harts=n, simulator=sha, totals=common, rows=rows)
    stored = json.dumps(record, indent=2, sort_keys=True) + "\n"
    if output.exists():
        if output.read_text() != stored:
            raise ValueError(f"{key} changed since original run")
    else:
        tmp = output.with_suffix(".tmp")
        tmp.write_text(stored)
        tmp.replace(output)
    return record


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("out", type=Path)
    parser.add_argument("--build", type=Path, default=Path(__file__).resolve().parents[1] / "build")
    parser.add_argument("--study", type=Path)
    parser.add_argument("--jobs", type=int, default=4)
    parser.add_argument("--resume", action="store_true")
    parser.add_argument("--verify-only", action="store_true", help="recheck every input and raw result without running RTL")
    parser.add_argument("--mix", choices=MIXES, help="run only the specified set of four jobs")
    args = parser.parse_args()
    args.study = args.study or args.build / "study"
    args.out.mkdir(parents=True, exist_ok=True)
    book = Path(os.environ["BOOK"]) / "src/test/resources/benchmark"
    manifest = json.loads((args.study / "manifest.json").read_text())
    control = json.loads((args.study / "drain.json").read_text())
    if len(manifest) != 22 or manifest.keys() != control.keys():
        raise ValueError("Need the full Chapter 19 manifest and D7 results")
    if digest(args.study / "drain.json") != "9aa6d48f49c75931e7ecc90fd6494dc281df460951705fa7568b0c789f40f8c1":
        raise ValueError("Use the D7 reference from the complete 22-image study")
    selected = [t for t in tasks(manifest) if not args.mix or t[0].startswith("mix-" + args.mix + "-")]
    queue = sorted(selected, key=lambda t: -sum(control[k]["cycles"] for k in t[2]) * t[1])
    with ThreadPoolExecutor(args.jobs) as pool:
        jobs = [pool.submit(run, t) for t in queue]
        try:
            for job in as_completed(jobs):
                entry = job.result()
                print(entry["key"], entry["totals"], flush=True)
        except BaseException:
            for job in jobs:
                job.cancel()
            raise
    print(f"Verified {len(queue)} launches against the D7 control.")
