"""Run each existing Zmmul image on the four-unit machine and check the whole stream."""
import argparse
from concurrent.futures import ThreadPoolExecutor, as_completed
import csv
import json
from pathlib import Path
import shutil
from tempfile import TemporaryDirectory
from types import SimpleNamespace

from build import require, sha, ISA
from run import measure


def compare(d, args):
    old = json.loads((d / "verified.json").read_text())
    name, opt = old["name"], old["opt"]
    require(old["isa"] == ISA["z"] and old["sha256"] == sha(d / "code.bin"), d)
    folder = args.out / opt / name / "z"
    folder.mkdir(exist_ok=True, parents=True)
    identity = folder / "sim.sha256"
    if args.resume and (folder / "matched.json").is_file():
        require(identity.read_text().strip() == args.digest, "changed simulator")
        record = json.loads((folder / "matched.json").read_text())
    else:
        for f in ("build.json", "code.bin", "code.elf"):
            if (d / f).is_file():
                shutil.copyfile(d / f, folder / f)
        identity.write_text(args.digest + "\n")
        # Write once to local temporary storage. Preserve small traces and
        # one common full stream per pair under the original hash.
        with TemporaryDirectory(dir=args.tmp) as tmp:
            raw = folder / "rtl.raw"
            keep = name in ("fir", "dsp")
            if not keep:
                require(not raw.exists() and not raw.is_symlink(), raw)
                raw.symlink_to((Path(tmp) / "stream").resolve())
            try:
                options = SimpleNamespace(dut=args.sim, checker=args.checker, existing=False)
                record = measure(folder, options, {})
                require(record["trace_sha256"] == old["trace_sha256"], "changed trace")
            finally:
                if not keep and raw.is_symlink():
                    raw.unlink()
        if name in ("fir", "dsp"):
            from spike_fir import verify
            require(verify(folder / "retirements", d / "full.spike", old["tohost"]) ==
                    record["retired"], "Spike mismatch")
    # All non-timing information must agree, including any FIR output checks.
    times = {"cycles", "issued", "redirects", "robFull", "memConflict",
             "kernel_start_exclusive", "kernel_end", "kernel_cycles"}
    require(record.keys() == old.keys() and
            all(record[k] == old[k] for k in old.keys() - times), (opt, name))
    (folder / "matched.json").write_text(json.dumps(record, indent=2) + "\n")
    print("MATCH", opt, name, old["cycles"], record["cycles"], record["retired"], flush=True)
    return record


def main():
    p = argparse.ArgumentParser(description=__doc__)
    for key in ("shared", "out", "sim", "checker"):
        p.add_argument(key, type=Path)
    p.add_argument("--tmp", type=Path)
    p.add_argument("--jobs", type=int, default=2)
    p.add_argument("--resume", action="store_true")
    p.add_argument("--select", nargs="+", help="run focused pilots only")
    args = p.parse_args()
    args.digest = sha(args.sim)
    dirs = [x.parent for x in args.shared.glob("*/*/z/verified.json")]
    require(len(dirs) == 45 and args.jobs >= 1 and args.out.resolve() != args.shared.resolve(),
            "expected two FIR, one archive and 42 paired product images in a separate tree")
    if args.select:
        dirs = [x for x in dirs if x.parent.name in args.select]
        require(set(args.select) == {x.parent.name for x in dirs}, "unknown program")
    dirs.sort(key=lambda x: -int(json.loads((x / "build.json").read_text())["retired"]))
    with ThreadPoolExecutor(args.jobs) as pool:
        futures = [pool.submit(compare, d, args) for d in dirs]
        rows = [x.result() for x in as_completed(futures)]
    rows.sort(key=lambda r: (r["opt"], r["name"]))
    with (args.out / ("pilot.csv" if args.select else "runs.csv")).open("w") as f:
        w = csv.DictWriter(f, list(dict.fromkeys(k for r in rows for k in r)), lineterminator="\n")
        w.writeheader()
        w.writerows(rows)
    print("Validated", len(rows), "complete retirement streams with simulator", args.digest)


if __name__ == "__main__":
    main()
