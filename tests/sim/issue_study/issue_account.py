"""Disjoint accounting for four issue slots. Do not add the separate retirement clock."""
import argparse
from pathlib import Path

from call_report import read_csv, write, require
from retirement_report import unique

FIELDS = ("cycles retired issued redirects recoveryBubbles memConflict forwarded occupiedRows "
          "pending contention partial postMem waitLoad decode rename stage dispatch rows "
          "blockedBank pending0").split()
for group, length in (("front", 5), ("ready", 5), ("issue", 5), ("idle", 6),
                      ("group", 5), ("types", 4), ("ageI", 4), ("ageC", 4),
                      ("headWait", 4), ("ends", 4), ("br", 2)):
    FIELDS.extend(group + str(i) for i in range(length))


def classify(r):
    a = {k: int(r[k]) for k in FIELDS}
    def vec(label, size=5):
        return [a[label + str(i)] for i in range(size)]
    def weighted(label):
        return sum(i * n for i, n in enumerate(vec(label)))
    t, n, f = a["cycles"], a["retired"], a["redirects"]
    require(sum(vec("front")) == sum(vec("group")) == sum(vec("issue")) == t and
            sum(vec("ready")) + f == t and a["front4"] == sum(vec("br", 2)) == f,
            "missing cycle")
    require(sum(vec("idle", 6)) == a["group0"] and a["idle0"] == a["recoveryBubbles"]
            and sum(vec("headWait", 4)) == sum(vec("idle", 6)[3:]), "retirement waits")
    require(sum(vec("types", 4)) == n == weighted("group") and
            weighted("issue") == a["issued"] and
            weighted("ready") == a["issued"] + a["blockedBank"], "grant history")
    # Priority: cleanup, empty waiting set, no eligible, short eligible
    # set, bank imbalance among eligible, then grants outside useful work.
    losses = dict(cleanup_slots=4*f, empty_slots=4*a["pending0"],
                  unready_slots=4*(a["ready0"] - a["pending0"]),
                  short_slots=sum((4-i)*vec("ready")[i] for i in (1, 2, 3)),
                  bank_slots=a["blockedBank"], excess_grants=a["issued"]-n)
    require(min(losses.values()) >= 0 and sum(losses.values()) + n == 4*t,
            "issue slots do not balance")
    return dict(**a, **losses)


def main():
    p = argparse.ArgumentParser(description=__doc__)
    for k in ("reference", "observed", "controls", "out"):
        p.add_argument("--" + k, type=Path, required=True)
    a = p.parse_args()
    base = unique([r for r in read_csv(a.reference) if r["build"] == "o1"], 22)
    after = unique(read_csv(a.observed), 22)
    require(base.keys() == after.keys(), "different images")
    rows = []
    for core, runs in (("drain", base), ("sustained", after)):
        controls = {r["name"]: r for r in read_csv(a.controls / "suite.csv")
                    if r["core"] == core and r["build"] == "o1"}
        observed = {r["name"]: r for r in read_csv(a.controls / "observer.csv")
                    if r["core"] == core}
        for k, r in sorted(runs.items()):
            name = k[1]
            c = controls[name]
            require(r["trace_sha256"] == c["trace"] and r["image_sha256"] == c["image_sha256"]
                    and all(r[j] == v for j, v in {**c, **observed[name]}.items()
                            if j in FIELDS), name)
            rows.append(dict(core=core, name=name, **classify(r)))
    write(a.out, rows)


if __name__ == "__main__":
    main()
