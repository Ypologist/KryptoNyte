"""Rebuild student tables from checked simulations and matched timing reports."""
from collections import defaultdict
from pathlib import Path
from statistics import geometric_mean
import argparse
import csv
import json
import subprocess
import sys

from physical import HARTS, maps, pilots

here = Path(__file__).resolve().parents[3] / "tests/sim"
sys.path.insert(0, str(here / "issue_study"))
from simul import MIXES, tasks


def metric(x):
    return format(x, ".12g") if isinstance(x, float) else x


def write(path, rows):
    with path.open("w") as f:
        output = csv.DictWriter(f, fieldnames=rows[0], lineterminator="\n")
        output.writeheader()
        for r in rows:
            output.writerow({k: metric(v) for k, v in r.items()})


def load(args):
    subprocess.run([sys.executable, here / "issue_study/simul.py", args.results, "--build", args.build,
                    "--study", args.study, "--verify-only"], check=True)
    manifest = json.loads((args.study / "manifest.json").read_text())
    records = []
    for key, n, names in tasks(manifest):
        row = json.loads((args.results / key / "result.json").read_text())
        if (row["key"], row["harts"], [h["name"] for h in row["rows"]]) != (key, n, names):
            raise ValueError(f"Invalid batch {key}")
        records.append(row)
    if len(records) != 94 or sum(len(r["rows"]) for r in records) != 202:
        raise ValueError("Expected 66 homogeneous batches and 28 batches of different jobs")
    return manifest, records


def cohort(row):
    return row["key"].rsplit("-", 2)[0] if row["key"].startswith("mix-") else row["key"].rsplit("-", 1)[0]


def compare(records, clocks, manifest):
    solo = {r["rows"][0]["name"]: r["totals"]["cycles"] for r in records
            if r["harts"] == 1 and r["key"].startswith("copies-")}
    if solo.keys() != manifest.keys():
        raise ValueError("Incomplete one-hart control")
    base = clocks["simul1"]["r2r"]
    elapsed, groups = defaultdict(int), defaultdict(list)
    batches, jobs, totals = [], [], []
    for r in records:
        n, t, label = r["harts"], r["totals"], cohort(r)
        clock = clocks[f"simul{n}"]["r2r"]
        c, key = t["cycles"], r["key"]
        # The host can evaluate independent batches in any order. This
        # offset models running them serially on one chip with a barrier.
        start = elapsed[label, n]
        elapsed[label, n] += c
        progress = []
        solo_sum = 0
        for h in r["rows"]:
            c0, end = solo[h["name"]], h["cycles"]
            progress.append(c0/end)
            solo_sum += c0
            jobs.append(dict(batch=key, harts=n, **h, image_sha256=manifest[h["name"]]["sha256"],
                             ipc=h["retired"]/end, solo_cycles=c0, added_cycles=end-c0,
                             projected_start_cycle=start, projected_finish_cycle=start+end, active_ms=end*clock/1e9,
                             projected_finish_ms=(start+end)*clock/1e9, added_ms=(end*clock-c0*base)/1e9,
                             MIPS=h["retired"]/end*1e6/clock, cycle_slowdown=end/c0,
                             time_slowdown=end*clock/(c0*base), normalized_progress=c0/end))
        batch = dict(batch=key, harts=n, **t, aggregate_ipc=t["retired"]/c,
                     makespan_ms=c*clock/1e9, MIPS=t["retired"]/c*1e6/clock,
                     solo_sum_cycles=solo_sum, cycle_speedup=solo_sum/c,
                     time_speedup=solo_sum*base/(c*clock), mixed_fraction=t["mixed"]/c,
                     contested_fraction=t["contested"]/c, issue_util=t["issued"]/(4*c),
                     progress_sum=sum(progress), jain=sum(progress)**2/(n*sum(x*x for x in progress)),
                     max_cycle_slowdown=1/min(progress), max_time_slowdown=clock/base/min(progress),
                     longest_gap=max(h["longestGap"] for h in r["rows"]))
        batches.append(batch)
        groups[label, n].append(batch)
        if label.startswith("copies-"):
            groups["suite", n].append(batch)

    for label in ["copies-" + name for name in manifest] + ["suite"] + ["mix-" + k for k in MIXES]:
        for n in HARTS:
            batch = groups[label, n]
            expected = 22 if label == "suite" else (4//n if label.startswith("mix-") else 1)
            if len(batch) != expected:
                raise ValueError(f"Missing batch {label}/{n}")
            # A homogeneous trial measures n jobs once. For equal work use
            # 4/n repetitions. The mixed cohorts already contain four jobs.
            multiplier = 1 if label.startswith("mix-") else 4//n

            def total(k):
                return multiplier * sum(r[k] for r in batch)

            instructions, cycles = total("retired"), total("cycles")
            c0 = total("solo_sum_cycles")
            count = multiplier*n*len(batch)
            design = clocks[f"simul{n}"]
            clock, limit = design["r2r"], design["overall"]
            seconds = cycles*clock/1e12
            if n == 1:
                if cycles != c0:
                    raise ValueError(f"Unmatched solo cycles for {label}")
                baseline = instructions, c0, count
            elif (instructions, c0, count) != baseline:
                raise ValueError(f"Unequal work for {label}")
            totals.append(dict(cohort=label, harts=n, jobs=count, measured_batches=len(batch),
                               repeats=multiplier, cycles=cycles, solo_sum_cycles=c0, retired=instructions,
                               aggregate_ipc=instructions/cycles,
                               gm_batch_ipc=geometric_mean(b["aggregate_ipc"] for b in batch),
                               r2r_ms=seconds*1e3, all_ms=cycles*limit/1e9,
                               cycle_speedup=c0/cycles, r2r_speedup=c0*base/(cycles*clock),
                               all_speedup=c0*clocks["simul1"]["overall"]/(cycles*limit),
                               MIPS=instructions/seconds/1e6, jobs_per_second=count/seconds,
                               MIPS_per_mm2=instructions/seconds/design["um2"],
                               issue_util=total("issued")/(4*cycles), mixed_cycles=total("mixed"),
                               mixed_fraction=total("mixed")/cycles, contested_fraction=total("contested")/cycles,
                               transfers_per_cycle=total("transfers")/cycles, min_batch_jain=min(b["jain"] for b in batch),
                               max_cycle_slowdown=max(b["max_cycle_slowdown"] for b in batch),
                               max_time_slowdown=max(b["max_time_slowdown"] for b in batch),
                               longest_gap=max(b["longest_gap"] for b in batch)))
    return jobs, batches, totals


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("results", "mapped", "d7", "budgets", "liberty", "lef", "out"):
        parser.add_argument("--" + name, type=Path, required=True)
    parser.add_argument("--build", type=Path, default=here / "build")
    parser.add_argument("--study", type=Path)
    parser.add_argument("--power", type=Path)
    args = parser.parse_args()
    args.study = args.study or args.build / "study"
    images, runs = load(args)
    timing, families = maps(args)
    jobs, batches, totals = compare(runs, timing, images)
    tables = dict(timing=list(timing.values()), stages=families, harts=jobs, batches=batches, work=totals)
    if args.power:
        tables["energy"] = pilots(args.power, args.results, timing)
    args.out.mkdir(parents=True, exist_ok=False)
    for name, rows in tables.items():
        write(args.out / f"smt-{name}.csv", rows)
        print(name, len(rows))
