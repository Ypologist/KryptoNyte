"""Reconcile D7 row experiments with complete retirements and matched ASAP7 STA."""
import argparse
import csv
from hashlib import sha256
from pathlib import Path
import re

from call_report import ROOT, RTL, areas, physical, read_csv, require, write
from report import row

HARDWARE = {
    "drain": RTL["drain"],
    "stream": "d45bea9215786dd49faf7c8c9caa094eb043319e6d53a37668856d5448a3147c",
    "sustained": "3d1e0b3b997b4c9280decce56e2cd7825977fa959e78c9c1f20d03c5bdb22b83",
}
COUNTERS = ("retired cycles issued taken redirects recoveryBubbles pending occupiedRows robFull "
            "prfFull contention memConflict forwarded predictedTaken allocations releases bypass "
            "group0 group1 group2 group3 group4").split()
OBS = ("issue0 issue1 issue2 issue3 issue4 ready0 ready1 ready2 ready3 ready4 "
       "idle0 idle1 idle2 idle3 idle4 idle5 front0 front1 front2 front3 front4 "
       "blockedBank partial postMem waitLoad").split()


def unique(rows, size):
    result = {(r["build"], r["program"]): r for r in rows}
    require(len(rows) == len(result) == size, "Missing or duplicate runs")
    return result


def controls(folder, out):
    runs = read_csv(folder / "controls.csv")
    index = {(r["core"], int(r["count"])): r for r in runs}
    require(len(index) == len(runs) == 9, "Missing control")
    trace = []
    for core in HARDWARE:
        for n in (64, 4096, 32768):
            r, ref = index[core, n], index["drain", n]
            for k in ("trace_sha256", "image_sha256"):
                require(re.fullmatch("[0-9a-f]{64}", ref[k]) and r[k] == ref[k], k)
            path = folder / f"{core}.{r['kind']}.{n}"
            require(sha256(Path(str(path) + ".bin").read_bytes()).hexdigest() == r["image_sha256"],
                    f"Wrong example image {path}")
        large = index[core, 32768]
        require(int(large["longest4"]) == {"drain": 1, "stream": 7, "sustained": 8192}[core],
                f"Streak changed in {core}")
        with (folder / f"{core}.independent.32768.execution").open() as f:
            header = next(f).split()
            for cycle in range(1, 34):
                line = dict(zip(header, next(f).split(), strict=True))
                require(int(line["cycle"]) == cycle, "Inconsistent cycle sequence")
                trace.append(dict(core=core, **line))
    write(out / "controls.csv", runs)
    write(out / "timeline.csv", trace)


def memory_example(targets, out):
    """Check the first blocked SW, forwarded LW, prefix and redirect against the ELF gate."""
    table = []
    for core in HARDWARE:
        path = targets / core / "speculation.6.exec"
        with path.open() as f:
            flow = list(csv.DictReader(f, delimiter=" "))
        end = next(i for i, r in enumerate(flow) if r["redirect"] == "1")
        rows = flow[:end + 1]
        require([int(r["cycle"]) for r in rows] == list(range(1, end + 2)), path)
        commits = [(int(r["cycle"]), pc) for r in rows for pc in r["retire_pcs"].split(",")
                   if pc not in ("", "-")]
        require([int(pc, 16) for _, pc in commits] == list(range(0x80000000, 0x80000044, 4)), path)
        seq = [cycle for cycle, _ in commits]
        tail = [39, 41, 43] if core == "drain" else [38, 39, 40]
        require(seq == [13, 17, 17, 17, 27, 29, 37, 37] + [tail[0]]*4 + [tail[1]]*4 + tail[2:],
                f"Changed first retirement groups in {path}")
        mem = [(int(r["cycle"]), r["mem"]) for r in rows if r["mem"] != "-"]
        require(mem == [(c, "wait") for c in range(21, 27)] + [(27, "ack")], path)
        require(rows[14]["issue_pcs"].startswith("80000010,80000014,") and
                rows[28]["forwarded"] == "1" and "80000018" in rows[30]["issue_pcs"].split(",")
                and end + 1 == tail[-1] + 1, f"Changed forwarding or recovery in {path}")
        table.append(dict(core=core, issue_pair=15, blocked=len(mem)-1, store=seq[4],
                          load=seq[5], consumer_issue=31, prefix=seq[6],
                          row2=seq[8], row3=seq[12], branch=seq[16], cleanup=end+1,
                          execution_sha256=sha256(path.read_bytes()).hexdigest()))
    write(out / "memory.csv", table)


def main():
    p = argparse.ArgumentParser(description=__doc__)
    for k in ("mapped", "budgets", "liberty", "lef", "work", "reference", "out"):
        p.add_argument("--" + k, type=Path, required=True)
    p.add_argument("--generated", type=Path, default=ROOT / "rtl/DeepNyte/rv32i/generated")
    p.add_argument("--timing-only", action="store_true")
    args = p.parse_args()
    args.out.mkdir(parents=True, exist_ok=True)
    area = areas(args.liberty, args.lef)
    timing, stages = {}, []
    for core in HARDWARE:
        entry, groups = physical(core, args, area, HARDWARE)
        full = row(args.mapped / core, area, {})
        for kind in ("inputs", "outputs", "through", "memory", "issue", "rename", "writeback"):
            for suffix in ("", "_from", "_to"):
                k = kind + suffix
                entry[k] = full.get(k, "")
        timing[core] = entry
        stages.extend(groups)
    write(args.out / "timing.csv", list(timing.values()))
    write(args.out / "stages.csv", stages)
    controls(args.work / "sanity", args.out)
    memory_example(args.generated.parent / "target", args.out)
    if args.timing_only:
        return
    reference = unique([r for r in read_csv(args.reference) if r["build"] in ("o1", "o3")], 43)
    observed = unique(read_csv(args.work / "observed/runs.csv"), 22)
    require(observed.keys() == {k for k in reference if k[0] == "o1"}, "Missing observations")
    suite, idle = [], []
    for core in HARDWARE:
        runs = reference if core == "drain" else unique(read_csv(args.work / core / "runs.csv"), 43)
        require(runs.keys() == reference.keys(), "Different compiler or workload")
        for key, ref in sorted(reference.items()):
            r = runs[key]
            result = r["expected"] if core == "drain" else r["result"]
            require(result == ref["expected"] and all(r[k] == ref[k] for k in
                    ("retired", "trace_sha256", "image_sha256", "taken")), f"Different work {key}")
            suite.append(dict(core=core, build=key[0], name=key[1], result=result,
                              trace=r["trace_sha256"], image_sha256=r["image_sha256"],
                              **{k: int(r[k]) for k in COUNTERS}))
            if core == "stream" or key[0] != "o1":
                continue
            obs = observed[key] if core == "sustained" else ref
            # Same model object files, different host observers. Require
            # every ordinary event counter as well as the output digest.
            require(r.items() <= obs.items(), f"Observer mismatch {key}")
            require(sum(int(obs[f"idle{i}"]) for i in range(6)) == int(r["group0"]),
                    f"Unexplained empty edges {key}")
            idle.append(dict(core=core, name=key[1], **{k: int(obs[k]) for k in OBS},
                             promises=obs.get("promises", ""), exchanges=obs.get("exchanges", "")))
    write(args.out / "suite.csv", suite)
    write(args.out / "observer.csv", idle)


if __name__ == "__main__":
    main()
