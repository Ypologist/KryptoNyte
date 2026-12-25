"""Derive paired and original cohorts from the verified target replay."""
from collections import defaultdict
from pathlib import Path
import sys
from btb_profile import read, write, require


def grouped(rows, keys):
    groups = defaultdict(list)
    for r in rows:
        groups[tuple(r[k] for k in keys)].append(r)
    return groups


def totals(rows, keys, fields):
    for values, group in grouped(rows, keys).items():
        yield dict(zip(keys, values), **{k: sum(int(x[k]) for x in group) for k in fields})


def main(directory):
    raw = {k: read(directory / (k + ".csv")) for k in
           ("baseline", "sites", "sweep", "reuse", "ras")}
    result = defaultdict(list)
    for b, size in (("o1", 22), ("o1", 21), ("o3", 21), ("runtime", 21)):
        group = dict(build=b, images=size)
        def select(name):
            return [x for x in raw[name] if x["build"] == b and
                    (size == 22 or x["program"] != "rv32i_bench")]
        baselines = select("baseline")
        programs = set(x["program"] for x in baselines)
        require(len(baselines) == len(programs) == size, group)
        require(all({r["program"] for r in select(t)} == programs for t in ("sites", "sweep", "ras")),
                "missing images")
        data = list(totals(baselines, (), [k for k in baselines[0] if k not in
                                           ("build", "program", "mpki")]))[0]
        data["conditional_accuracy"] = 1 - data["conditional_redirects"] / data["conditional"]
        data["mpki"] = data["redirects"] * 1000 / data["retired"]
        result["directions"].append(dict(**group, **data))
        for kind in ("all", "conditional", "jal", "jalr", "return", "indirect"):
            sites = [s for s in select("sites") if kind in ("all", s["kind"]) or
                     (kind == "jalr" and s["kind"] in ("return", "indirect"))]
            # Same numerical address in different images denotes different sites.
            hot = sorted((int(s["count"]) for s in sites), reverse=True)
            running = k = 0
            while 10 * running < 9 * sum(hot):
                running += hot[k]
                k += 1
            result["concentration"].append(dict(**group, kind=kind, pcs=len(hot),
                dynamic=sum(hot), taken=sum(int(s["taken"]) for s in sites),
                pc_target_pairs=sum(int(s["targets"]) for s in sites),
                multi_pcs=sum(int(s["targets"]) > 1 for s in sites),
                multi_events=sum(int(s["count"]) for s in sites if int(s["targets"]) > 1),
                top1=sum(hot[:1]), top8=sum(hot[:8]), pcs_for_90pct=k,
                dominant=sum(int(s["dominant"]) for s in sites)))
        reuse = grouped(select("reuse"), ("scope", "phase"))
        sweep = select("sweep")
        require(len(sweep) == 64 * size, "incomplete sweep")
        for a in totals(sweep, ("scope", "phase", "entries", "ways"),
                        ("accesses", "hits", "correct", "wrong_target", "cold",
                         "capacity", "conflict")):
            require(a["hits"] == a["correct"] + a["wrong_target"] and
                    a["accesses"] == sum(a[x] for x in ("hits", "cold", "capacity", "conflict")),
                    "target accounting")
            require(a["accesses"] == (data["jalr"] if a["scope"] == "jalr" else
                    data["jalr"] + data["jal"] + data["true_taken"] + data["false_negative"]),
                    "access population")
            h = reuse[a["scope"], a["phase"]]
            require(sum(int(r["count"]) for r in h) == a["accesses"], "reuse population")
            a["fa_hits"] = sum(int(r["count"]) for r in h
                               if 0 <= int(r["distance"]) < int(a["entries"]))
            a["residual_mpki"] = ((data["redirects"]-a["correct"]) * 1000 / data["retired"]
                                   if a["scope"] == "jalr" else "")
            result["sizes"].append(dict(**group, **a))
        for a in totals(select("ras"), ("depth",), ("returns", "empty", "correct")):
            require(a["returns"] == data["returns"] and a["correct"] + a["empty"] <= a["returns"],
                    "return accounting")
            result["returns"].append(dict(**group, **a))
    for k, rows in result.items():
        write(directory / (k + ".csv"), rows)


if __name__ == "__main__":
    main(Path(sys.argv[1]))
