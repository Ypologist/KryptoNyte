"""Replay the verified, in-order D7 workload streams without resimulating RTL."""
import argparse
import csv
import hashlib
import subprocess
from pathlib import Path


def read(path):
    with path.open() as f:
        return list(csv.DictReader(f))


def write(path, rows):
    with path.open("w", newline="") as f:
        writer = csv.DictWriter(f, fieldnames=list(rows[0]), lineterminator="\n")
        writer.writeheader()
        writer.writerows(rows)


def require(ok, detail):
    if not ok:
        raise ValueError(detail)


def summarize(row, directory, counts):
    sites = read(directory / "sites.csv")
    n, taken, indirect = counts
    require(n == int(row["retired"]) and indirect == int(row["djalr"]) and
            taken == sum(int(row[k]) for k in ("taken", "djal", "djalr")), row["program"])
    out = {}
    for kind in ("conditional", "jal", "indirect", "return", "jalr", "all"):
        subset = [s for s in sites if kind == "all" or s["kind"] == kind or
                  (kind == "jalr" and s["kind"] in {"return", "indirect"})]
        hot = sorted((int(s["count"]) for s in subset), reverse=True)
        out[kind] = dict(kind=kind, instructions=sum(hot), pcs=len(hot),
                         taken=sum(int(s["taken"]) for s in subset),
                         targets=sum(int(s["targets"]) for s in subset),
                         multi_pcs=sum(int(s["targets"]) > 1 for s in subset),
                         multi_events=sum(int(s["count"]) for s in subset if int(s["targets"]) > 1),
                         top1=sum(hot[:1]), top8=sum(hot[:8]),
                         dominant=sum(int(s["dominant"]) for s in subset))
    for kind, key in (("conditional", "dbr"), ("jal", "djal"), ("jalr", "djalr")):
        require(out[kind]["instructions"] == int(row[key]), kind)
    require(out["conditional"]["taken"] == int(row["taken"]), "conditional directions")
    # D7 counts a correct taken prediction only when the instruction retires.
    # All JALs are taken and predicted correctly. JALR always redirects.
    true_taken = int(row["predictedTaken"]) - int(row["djal"])
    false_negative = int(row["taken"]) - true_taken
    false_positive = int(row["br0"]) - false_negative
    true_negative = int(row["dbr"]) - int(row["taken"]) - false_positive
    require(min(true_taken, false_negative, false_positive, true_negative) >= 0 and
            int(row["br1"]) == indirect and
            int(row["redirects"]) == indirect + int(row["br0"]), "D7 redirect partition")
    baseline = dict(retired=n, cycles=int(row["cycles"]), conditional=int(row["dbr"]),
                    true_taken=true_taken, false_negative=false_negative,
                    false_positive=false_positive, true_negative=true_negative,
                    conditional_redirects=int(row["br0"]), jal=int(row["djal"]),
                    jalr=indirect, returns=out["return"]["instructions"],
                    redirects=int(row["redirects"]), mpki=f"{1000*int(row['redirects'])/n:.7f}")
    return baseline, list(out.values())


def main():
    ap = argparse.ArgumentParser(description=__doc__)
    for name in ("reference", "manifest", "binary", "out"):
        ap.add_argument("--" + name, type=Path, required=True)
    args = ap.parse_args()
    key = lambda r: (r["build"], r["program"])
    ref = {key(r): r for r in read(args.reference)}
    files = read(args.manifest)
    require(len(files) == len(ref) == 64 and {key(r) for r in files} == set(ref), "cohort")
    tables = {k: [] for k in ("baseline", "classes", "sweep", "reuse", "ras", "sites")}
    for item in files:
        b, p = key(item)
        r = ref[b, p]
        src = Path(item["path"])
        d = args.out / (b + "-" + p)
        d.mkdir(exist_ok=True, parents=True)
        with src.open("rb") as f:
            require(hashlib.file_digest(f, "sha256").hexdigest() == r["trace_sha256"], src)
        result = subprocess.check_output([args.binary, src, d], text=True)
        summary, by_class = summarize(r, d, tuple(map(int, result.split())))
        for k in tables:
            rows = [summary] if k == "baseline" else by_class if k == "classes" else read(d / (k + ".csv"))
            tables[k].extend(dict(build=b, program=p, **x) for x in rows)
        print(b, p, result.strip(), flush=True)
    for k, rows in tables.items():
        write(args.out / (k + ".csv"), rows)


if __name__ == "__main__":
    main()
