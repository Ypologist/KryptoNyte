"""Check the two fetch timelines and account for WB address hints on original programs."""
import csv
from hashlib import sha256

from call_report import require, write


def directed(targets, out):
    rows = []
    for mode in ("stack", "ahead"):
        source = targets / mode / "speculation.6.exec"
        with source.open() as f:
            trace = list(csv.DictReader(f, delimiter=" "))
        require(all(int(r["cycle"]) == i for i, r in enumerate(trace, 1)), "clock sequence")
        clean = next(i for i, r in enumerate(trace) if r["redirect"] == "1")
        require(clean == 40 and trace[clean - 1]["retire_pcs"] == "80000040,", "redirect PC")
        target = "80000030"
        first = next(r for r in trace[clean:] if r["retire_pcs"] != "-")
        require(first["retire_pcs"] == target + ",80000034,80000038,", "restored prefix")
        issue = next(r for r in trace[clean:] if target in r["issue_pcs"].split(","))
        require((int(issue["cycle"]), int(first["cycle"])) ==
                ((48, 54) if mode == "stack" else (47, 53)), "restart latency")
        if mode == "ahead":
            require([int(r["cycle"]) for r in trace[:clean + 1] if r["parked"] == "1"] ==
                    list(range(23, 42)), "early address lifetime")
            require(all(r["fetch_pc"] == target for r in trace[22:41]) and
                    trace[41]["fetch_pc"] == "80000040", "target or successor address")
            require([int(r["cycle"]) for r in trace[:clean + 1] if r["reused"] == "1"]
                    == [41], "unvalidated reuse")
        rows.append(dict(core=mode, first_park=23 if mode == "ahead" else "", retire=40,
                         cleanup=41, issue=issue["cycle"], resumed=first["cycle"],
                         empty=int(first["cycle"])-41,
                         sha256=sha256(source.read_bytes()).hexdigest()))
    write(out / "redirect.csv", rows)


def accounts(results, times, out):
    rows, observations = [], []
    for k, r in sorted(results["ahead"].items()):
        a = {key: int(r[key]) for key in ("earlyUsed", "earlyWrong", "parked", "redirects",
             "recoveryBubbles", "cycles", "issued", "retired", "branches", "jumps")}
        bins = [int(r[f"controlIssue{i}"]) for i in range(5)]
        grants = sum(i*v for i, v in enumerate(bins))
        require(sum(bins) == a["cycles"] and
                a["branches"] + a["jumps"] <= grants <= a["issued"], "control grants")
        cold = a["redirects"]-a["earlyUsed"]-a["earlyWrong"]
        require(cold >= 0 and a["parked"] >= a["earlyUsed"] + a["earlyWrong"],
                "correction partition")
        h = {field: int(r[field]) for field in (
             "pending0 blockedBank partial postMem waitLoad rows dispatch decode rename "
             "stage underHint cleanup promises exchanges").split()}
        for bucket, n in (("resolved", 5), ("unresolved", 33), ("front", 5), ("ready", 5),
                          ("issue", 5), ("idle", 6), ("types", 4), ("ageI", 4),
                          ("ageC", 4), ("headWait", 4), ("ends", 4)):
            v = [int(r[f"{bucket}{i}"]) for i in range(n)]
            h.update({f"{bucket}{i}": x for i, x in enumerate(v)})
            count = (int(r["group0"]) if bucket == "idle" else
                     a["cycles"] if bucket in ("front", "issue") else
                     a["cycles"]-a["redirects"] if bucket in ("ready", "resolved", "unresolved")
                     else a["retired"] if bucket == "types" else None)
            require(count is None or count == sum(v), (k, bucket))
        require(h["cleanup"] == h["front4"] == a["redirects"] and
                h["idle0"] == a["recoveryBubbles"] and h["pending0"] <= h["ready0"] and
                sum(i*h[f"issue{i}"] for i in range(5)) == a["issued"] ==
                sum(i*h[f"ready{i}"] for i in range(5))-h["blockedBank"] and
                h["underHint"] <= a["parked"], (k, "observer"))
        observations.append(dict(build=k[0], name=k[1], **h))
        base = results["stack"][k]
        saved = int(base["cycles"])-a["cycles"]
        gap = int(base["recoveryBubbles"])-a["recoveryBubbles"]
        speed = int(base["cycles"]) * times["stack"]["r2r"] / (a["cycles"] * times["ahead"]["r2r"])
        rows.append(dict(build=k[0], name=k[1], **a, cold=cold, saved=saved,
                         gap_saved=gap, other_saved=saved-gap, grants=grants,
                         **{f"controlIssue{i}": n for i, n in enumerate(bins)},
                         speedup_vs_stack=f"{speed:.9f}"))
    write(out / "steering.csv", rows)
    write(out / "window.csv", observations)
