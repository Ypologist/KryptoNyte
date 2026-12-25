#!/usr/bin/env python3
"""Count grants and commits including zeroes, and check every architectural record."""
import argparse
import csv
import hashlib
import itertools
import re
from pathlib import Path
import struct
import subprocess

from retirement_sanity import BASE, TOHOST, addi, lui, program, sw

WIDTH = {**{f"issue{i}": i for i in range(1, 5)}, "reorder": 1,
         "unified": 2, "early": 2,
         "specu": 2, "pair32": 2, "balanced": 2, "combined": 2,
         "quad32": 4, "quad64": 4, "deep": 4, "retimed": 4, "credit": 4,
         "names72": 4, "names76": 4,
         "drain": 4, "sustained": 4, "ahead": 4, "relay": 4, "tandem": 4, "tagwatch": 4, "scout": 4, "coupled": 4, "tag": 4}


def require(test, msg):
    if not test:
        raise ValueError(msg)


def fixture(kind, n):
    """Construct an independent expected stream, including the terminal store."""
    data = []
    def emit(word, rd=0, value=0, addr=0, mask=0, store=0, skip=False):
        if not skip:
            data.append(struct.pack("<7I", BASE + 4 * len(words), word, rd, value, addr, mask, store))
        words.append(word)
    words = []
    if kind in ("independent", "dependent"):
        binary, instructions, expected = program(kind, n)
        for i, value in enumerate(expected):
            emit(instructions[i], i % 31 + 1 if kind == "independent" else 1, value)
    else:
        emit(lui(31, 0x80040), 31, TOHOST)
        emit(addi(1, 0, 1), 1, 1)
        for _ in range(n):
            if kind == "redirect":
                emit(0x00000463)  # beq zero,zero,+8
                emit(sw(1, 31), skip=True)
            elif kind == "load":
                emit(0x004fa103, 2, 0, TOHOST + 4)  # lw x2,4(x31)
                emit(addi(3, 2, 1), 3, 1)
            else:
                raise ValueError(kind)
    emit(lui(31, 0x80040), 31, TOHOST)
    emit(addi(1, 0, 1), 1, 1)
    emit(sw(1, 31), addr=TOHOST, mask=15, store=1)
    image = struct.pack(f"<{len(words)}I", *words)
    if kind in ("independent", "dependent"):
        require(binary == image, "changed #73 fixture")
    return image, b"".join(data)


def stats(line):
    return dict(kv.split("=", 1) for kv in line.split() if "=" in kv)


def observe(sim, work, kind, n, wait, width, contexts=0):
    work.mkdir(parents=True, exist_ok=True)
    image, ref = fixture(kind, n)
    binary, trace, report = (work / f for f in ("code.bin", "cycles.txt", "stats.txt"))
    binary.write_bytes(image)
    cmd = [str(sim), "--max-cycles", "500000", "--wait-cycles", str(wait)]
    for _ in range(contexts or 1):
        cmd.extend(["--bin", str(binary), "--tohost", hex(TOHOST)])
    digest = hashlib.sha256(ref).hexdigest()
    if contexts:
        cmd.extend(["--out", str(work), "--events", str(trace)])
        subprocess.run(cmd, check=True)
        total, *harts = [stats(line) for line in report.read_text().splitlines()]
        require(len(harts) == contexts, "hart count")
        for i, h in enumerate(harts):
            require(int(h["hart"]) == i and h["result"] == "1" and h["trace"] == digest
                    and int(h["retired"]) * 28 == len(ref), f"hart mismatch {i} {work}")
        def cycles(f):
            next(f)
            for line in f:
                c, lanes, owner, mem, pcs, redirects = line.split()
                yield dict(cycle=c, grants=lanes.count(":"), commits=pcs.count(","),
                           memory=mem, redirect=bool(int(redirects)))
    else:
        cmd.extend(["--log", str(report), "--cadence", str(trace)])
        actual = subprocess.run(cmd, check=True, stdout=subprocess.PIPE).stdout
        require(actual == ref, f"retirement stream differs {work}")
        total = stats(report.read_text())
        require(total["result"] == "1", "incorrect mailbox")
        def cycles(f):
            return csv.DictReader(f, delimiter=" ")

    grants, commits = [], []
    counters = dict.fromkeys(["rob", "prf", "bank", "redirect", "wait", "ack"], 0)
    with trace.open() as f:
        for i, row in enumerate(cycles(f), start=1):
            require(int(row["cycle"]) == i, "missing cycle")
            grants.append(int(row["grants"]))
            commits.append(int(row["commits"]))
            for k in ("rob", "prf", "bank"):
                counters[k] += int(row.get(k, 0))
            counters["redirect"] += int(row.get("redirect", row.get("block") == "7"))
            for k in ("wait", "ack"):
                counters[k] += row["memory"] == k
    require(len(commits) == int(total["cycles"]) and sum(commits) == int(total["retired"])
            and sum(commits)*28 == len(ref)*(contexts or 1), "cycle/retirement accounting")
    if not contexts:
        require([commits.count(i) for i in range(5)] == [int(total[f"group{i}"]) for i in range(5)],
                "retirement histogram")
    transfers = (n + 1 if kind == "load" else 1) * (contexts or 1)
    delay = wait + sum(i % (wait + 1) for i in range(1, transfers))
    require(counters["ack"] == transfers and counters["wait"] == delay, "memory schedule")
    if "issued" in total:
        require(sum(grants) == int(total["issued"]), "issue accounting")
    if contexts:
        counters.update(rob=sum(int(h["robFull"]) for h in harts), prf="", bank=total["contested"])
    elif "robFull" not in total:
        counters.update(rob="", prf="", bank="")
    else:
        require(all(counters[k] == int(total[j]) for k, j in
                    (("rob", "robFull"), ("prf", "prfFull"), ("bank", "contention"))), "stall counters")
    fields = {}
    for tag, seq in (("grant", grants), ("commit", commits)):
        require(min(seq) >= 0 and max(seq) <= width, "bad width")
        fields.update({f"{tag}{i}": seq.count(i) for i in range(5)})
        fields[tag + "_streak"] = max((sum(1 for _ in g) for w, g in itertools.groupby(seq)
                                       if w == width), default=0)
    return dict(width=width, active=contexts or 1, kind=kind, count=n, waits=wait,
                cycles=len(commits), retired=sum(commits), issued=sum(grants), **fields,
                **counters, image_sha256=hashlib.sha256(image).hexdigest(), trace_sha256=digest)


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--build", type=Path, required=True)
    p.add_argument("--out", type=Path, required=True)
    p.add_argument("--smt", action="store_true", help="use the SimulNyte events interface")
    p.add_argument("--active", type=int, action="append", help="select an SMT hart count (repeatable, default all)")
    p.add_argument("cores", nargs="+")
    args = p.parse_args()
    if args.active and not args.smt:
        p.error("--active requires --smt")
    tests = (("independent", 4096, 0), ("independent", 32768, 0), ("dependent", 64, 0),
             ("load", 64, 0), ("load", 64, 6), ("redirect", 32, 0))
    rows = []
    for core in args.cores:
        if args.smt:
            if not re.fullmatch(r"(simul|solo)[124]", core):
                p.error("Use --smt with simul1/2/4 or solo1/2/4")
        elif core not in WIDTH:
            p.error(f"Unknown scalar core {core}")
        sim = args.build / (core + "_sim")
        width = 4 if args.smt else WIDTH[core]
        counts = [0]
        if args.smt:
            capacity = int(core[-1])
            counts = sorted(set(args.active or range(1, capacity + 1)))
            if any(h < 1 or h > capacity for h in counts):
                p.error(f"Use 1 to {capacity} active harts for {core}")
        for h in counts:
            start = len(rows)
            for kind, n, wait in tests:
                folder = args.out / core / f"{h}-{kind}-{n}-{wait}"
                row = observe(sim, folder, kind, n, wait, width, h)
                rows.append(dict(core=core, **row))
            a, b = rows[start:start+2]
            rate = (b["retired"] - a["retired"]) / (b["cycles"] - a["cycles"])
            print(f"{core} active={h or 1}: {rate:.6f} ADDIs/cycle, full runs "
                  f"{b['grant_streak']}/{b['commit_streak']}", flush=True)
    with (args.out / "cadence.csv").open("w", newline="") as f:
        writer = csv.DictWriter(f, fieldnames=rows[0], lineterminator="\n")
        writer.writeheader()
        writer.writerows(rows)


if __name__ == "__main__":
    main()
