"""Run all complete images on each RTL implementation and check retirement."""
from concurrent.futures import ThreadPoolExecutor, as_completed
import hashlib
import json
import os
from pathlib import Path
import subprocess

build = Path(__file__).resolve().parent.parent / "build"
out = build / "study"
manifest = json.loads((out / "manifest.json").read_text())
images = Path(os.environ["BOOK"]) / "src/test/resources/benchmark"
widths = range(1, 5)


def run(name, width, simulator=None):
    info = manifest[name]
    binary = (images if name == "rv32i_bench" else out) / f"{name}.bin"
    if hashlib.sha256(binary.read_bytes()).hexdigest() != info["sha256"]:
        raise ValueError(f"{name} changed after reference run")
    log = out / f"{name}.{simulator or width}.log"
    cmd = [build / (simulator or f"issue{width}_sim"), "--bin", binary, "--tohost", str(info["tohost"]),
           "--max-cycles", str(info["limit"]), "--log", log]
    h = hashlib.sha256()
    length = 0
    with subprocess.Popen(cmd, stdout=subprocess.PIPE) as sim:
        while block := sim.stdout.read(256 * 1024):
            h.update(block)
            length += len(block)
        if sim.wait() != 0:
            raise RuntimeError(f"{name} width {width} failed")
    row = {k: int(v) for k, v in (pair.split("=") for pair in log.read_text().split())}
    if row["retired"] != info["retired"] or row["result"] != info["expected"] or length != 28 * info["retired"]:
        raise ValueError(f"{name} width {width} disagrees with reference, {length} bytes, {row}, {info}")
    reasons = "full refill raw waw port control loadUse redirects wait stop".split()
    if (sum(row[r] for r in reasons) != row["cycles"]
            or sum(row[f"group{i}"] for i in range(width + 1)) != row["cycles"]
            or sum(i * row[f"group{i}"] for i in range(width + 1)) != row["retired"]):
        raise ValueError(f"Inconsistent counters for {name} width {width}")
    row["trace"] = h.hexdigest()
    return row


def main():
    results = {name: {} for name in manifest}
    if len(results) != 22:
        raise ValueError("Incomplete suite")
    # Longest jobs first. Validate the whole stream without keeping huge traces.
    with ThreadPoolExecutor(max_workers=int(os.getenv("JOBS", 4))) as pool:
        jobs = {pool.submit(run, name, width): (name, width)
                for name in sorted(manifest, key=lambda n: -manifest[n]["retired"])
                for width in reversed(widths)}
        for future in as_completed(jobs):
            name, width = jobs[future]
            try:
                row = future.result()
            except Exception:
                for job in jobs:
                    job.cancel()
                raise
            results[name][width] = row
            print(name, width, row["retired"], row["cycles"], row["trace"][:12], flush=True)
    for name, rows in results.items():
        for field in ("trace", "retired", "result", "loads", "stores", "branches", "taken", "jumps"):
            if len({rows[w][field] for w in widths}) != 1:
                raise ValueError(f"Widths disagree on {name} {field}")
    (out / "measurements.json").write_text(json.dumps(results, indent=2, sort_keys=True) + "\n")
    print(f"Verified all {len(results)} images at {len(widths)} widths.")


if __name__ == "__main__":
    main()
