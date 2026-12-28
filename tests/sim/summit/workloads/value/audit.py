"""Replay the retirement accounting, not the workload. No simulator required."""
from collections import Counter
import csv
from hashlib import sha256
from pathlib import Path
import re
import subprocess as sp
import sys


def check(value, reason):
    if not value:
        raise ValueError(reason)


def digest(path):
    h = sha256()
    with path.open("rb") as stream:
        for buf in iter(lambda: stream.read(1024*1024), b""):
            h.update(buf)
    return h.hexdigest()


def kind(word):
    """Integer destination loads (except x0) and scalar FP loads, RV64GC."""
    if word & 3 == 3:
        if word & 0x7f == 3 and word & 0xf80:
            return "int"
        if word & 0x7f == 7:
            return "fp"
    elif word & 3 in (0, 2):
        f = word >> 13
        if f == 1:  # C.FLD, C.FLDSP
            return "fp"
        if f in (2, 3) and (word & 3 == 0 or word & 0xf80):
            return "int"  # C.LW, C.LD, C.LWSP, C.LDSP
    return "other"


def interval(trace, begin, end):
    h, raw = sha256(), sha256()
    loads, local = Counter(), Counter()
    first = stop = -1
    prior = -1
    with trace.open("rb") as src:
        for i, row in enumerate(src):
            tick, rest = row.split(b" ", 1)
            # Raw binds every tick independently. The second digest omits only
            # cycle numbers so equal retirement streams can execute at different rates.
            raw.update(row)
            h.update(rest)
            t = int(tick)
            hart, _, pc, word, dest, _, _ = rest.split()
            pc = int(pc, 16)
            check(hart == b"0" and t >= prior, "out of order")
            if pc == begin:
                check(first == -1, "two starts")
                first, start = i, t
            if pc == end:
                check(first >= 0 and i > first and stop == -1, "bad end")
                stop, last = i, prior
            category = kind(int(word, 16))
            if category == "int":
                check(dest.startswith(b"x") and dest != b"x0", "bad destination")
            if category == "fp":
                check(dest.startswith(b"f"), "bad FP destination")
            loads[category] += 1
            if first >= 0 and stop == -1:
                local[category] += 1
            prior = t
    check(stop > first >= 0 and last >= start, "missing kernel boundary")
    return dict(events=h.hexdigest(), retired=i+1, startIndex=first, stopIndex=stop,
                first=start, last=last, work=stop-first, clocks=last-start+1,
                intLoad=loads["int"], fpLoad=loads["fp"],
                roiInt=local["int"], roiFp=local["fp"], trace=raw.hexdigest())


def collect(name, image, run, policy):
    elf = image / "kernel.elf"
    ref = image / "reference"
    check((run / "pass.rc").read_text().strip() == "0", name)
    sp.run(["sha256sum", "-c", "--quiet", "receipt"], cwd=run, check=True)
    sim, code, reference = [x.split("  ", 1)[0] for x in (run/"inputs").read_text().splitlines()]
    check(code == digest(elf) and reference == digest(ref), "input changed")
    opts = dict(line.split("=", 1) for line in (run/"config").read_text().splitlines()[1:])
    expected = dict(AHEAD=0, BRANCHES=160, BROOK=0, FOLD=3, GROVE=1, LATE=1, LOADS=96,
                    RELAY=policy, RESERVE=160, STORES=64, TIDE=0, WEAVE=1, WINDOW=160,
                    PREFER_ERROR=1)
    check(opts == {"SUMMIT_"+k: str(v) for k, v in expected.items()}, opts)
    text = (run/"rtl.log").read_text()
    for mark in ("terrace cores=1 banks=8 line=64 reads=2 hit=1 mshr=3 delay=8/24/90 random=0 prefetch=0",
                 "grove h=0 policy=1 ", "cairn h=0 prefer=1 ", "estuary mode=1 ",
                 "weave h=0 enabled=1 ", "tide h=0 enabled=0 ", "ahead h=0 mode=0 ",
                 "fold h=0 mode=3 ", "brook policy=0 ", " width=10"):
        check(mark in text, mark)

    def line(prefix):
        row, = [s for s in text.splitlines() if s.startswith(prefix)]
        return {k: int(v) if v.isdigit() else v for k, v in re.findall(r"(\w+)=([\w,]+)", row)}

    nm = sp.check_output(["riscv64-unknown-elf-nm", str(elf)], text=True)
    tag = "bfs" if name.startswith("bfs-") else "roi"

    def sym(part):
        addr, = re.findall(r"^([0-9a-f]+) T " + tag + "_" + part + "$", nm, re.M)
        return int(addr, 16)
    start, stop = sym("begin"), sym("end")
    data = interval(run / "retire.trace", start, stop)
    saved = {name: digest for digest, name in
             (s.split("  ", 1) for s in (run / "receipt").read_text().splitlines())}
    check(data["trace"] == saved["retire.trace"], "timestamps changed")
    s, h, r = line("shared mode="), line("hart=0 "), line("relay h=0 ")
    mem = line("hierarchy iLookup=")
    ld = line("demand h=0 kind=early ")
    check(s["mode"] == "terrace" and s["traps"] == "0,0" and
          s["exit"] == s["visible"] == 1 and s["check"] == 0, name)
    check(s["retired"] == str(data["retired"]) + ",0" and
          data["retired"] == h["retired"] == line("matched=")["matched"], "Spike length")
    check(h["cycles"] == s["cycles"] > data["last"], "time range")
    check(r["policy"] == policy and r["mr"] == r["okR"] == r["wrongR"] == r["alias"] == 0,
          "policy or memory rename")
    check(r["vp"] == r["okV"]+r["wrongV"]+r["discarded"] and (policy or not r["vp"]),
          "offer conservation")
    check(0 <= r["consumers"] <= h["issue"] and (r["vp"] or not r["consumers"]),
          "tentative consumers count grants, not unique architected users")
    check(r["okV"] <= data["intLoad"] and r["wrongV"] <= h["replay"], "coverage")
    check(ld["tagHit"] + ld["tagMiss"] == ld["first"], "access accounting")
    def histogram(key, length):
        row, = [r for r in text.splitlines() if r.startswith(key + " ")]
        bins = list(map(int, row.split()[1:]))
        check(len(bins) == length and min(bins) >= 0, key)
        return bins

    events = {}
    for key, total in (("issue", h["issue"]), ("retire", data["retired"])):
        bins = histogram(key + "0", 11)
        check(sum(bins) == s["cycles"] and sum(n*v for n,v in enumerate(bins)) == total, key)
        events.update({key + str(n): v for n, v in enumerate(bins)})
    idle = histogram("noCommit0", 9)
    check(sum(idle) == events["retire0"] and not idle[1], "retirement accounting")
    events.update(zip(("inactive", "prefix", "empty", "pending", "blocked", "load", "store",
                       "branch", "other"), idle))
    window = line("window h=0 ")
    direction = line("grove h=0 ")
    check(window["peak"] <= 160, "window limit")
    return dict(name=name, policy=policy, sim=sim, elf=code, reference=reference,
                begin=hex(start), end=hex(stop), **data, cycles=s["cycles"],
                **{k: r[k] for k in ("vp", "okV", "wrongV", "discarded", "consumers")},
                replay=h["replay"], issue=h["issue"], redirects=h["redirects"],
                early=ld["first"], firstMiss=ld["tagMiss"], dFill=mem["dAlloc"],
                read=mem["ramRead"], write=mem["ramWrite"], bank=mem["conflict"],
                busy=mem["full"], retry=mem["replay"], full=window["full"],
                windowEmpty=window["empty"], peak=window["peak"], issuedEarly=ld["accepted"],
                hit=ld["tagHit"], peakMSHR=mem["mshrPeak"], conditional=direction["branches"],
                wrongDir=direction["wrong"], **events)


def pair(name, image, folder):
    rows = [collect(name, image, folder / str(p), p) for p in (0, 1)]
    a, b = rows
    for field in ("sim", "elf", "reference", "events", "retired", "begin", "end",
                  "startIndex", "stopIndex", "work", "intLoad", "fpLoad", "roiInt", "roiFp"):
        check(a[field] == b[field], (name, field))
    return rows


if __name__ == "__main__":
    label, folder, runs = sys.argv[1:]
    rows = pair(label, Path(folder), Path(runs))
    w = csv.DictWriter(sys.stdout, fieldnames=rows[0], lineterminator="\n")
    w.writeheader()
    w.writerows(rows)
