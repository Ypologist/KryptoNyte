"""Report raw counts, equal-image geomeans and core-only mapping estimates."""
import json
from math import prod
from pathlib import Path
import re
import sys

out = Path(__file__).resolve().parents[1] / "build/study"


def summary(config, direct=False):
    data = json.loads((out / f"{config}.json").read_text())
    if len(data) != 22:
        raise ValueError("Incomplete measurement set")
    print("image retired cycles IPC retirement_sha256")
    for name, row in data.items():
        n, t = row["retired"], row["cycles"]
        print(name, n, t, f"{n/t:.6f}", row["trace"])

    def total(key):
        return sum(r[key] for r in data.values())

    ipc = prod(r["retired"] / r["cycles"] for r in data.values()) ** (1 / len(data))
    print(config, "retired", total("retired"), "cycles", total("cycles"),
          "IPC", f"{ipc:.6f}", "CPI", f"{1/ipc:.6f}")
    events = "branches jumps redirects recoveries recoveryBubbles predictedTaken forwarded loads"
    for key in events.split():
        print(key, total(key))
    misses = total("redirects")
    if "retiredMisses" in next(iter(data.values())):
        misses = total("retiredMisses")
        print("retired prediction misses", misses)
        print("other redirects including squashed work", total("redirects") - misses)
        for key in ("excessReady", "imbalanced", "sameBank"):
            print(key, total(key), f"{total(key)/total('cycles'):.6f}")
    print("miss fraction of retired control transfers", misses / (total("branches") + total("jumps")))
    print("empty cycles after a retiring prediction miss", total("recoveryBubbles") / total("recoveries"))
    print("cycle fractions or mean entries, including speculative activity")
    for key in "robFull prfFull contention bypass memConflict pending occupiedRows issued group0 group2 group4".split():
        print(key, total(key), f"{total(key)/total('cycles'):.6f}")

    flow = "preview-" if direct else ""
    path = out / f"synth-{flow}{config}"
    mapped = (path / "map.log").read_text()
    sta = (path / "sta.log").read_text()
    cells = int(re.findall(r"Number of cells:\s+(\d+)", mapped)[-1])
    area = float(re.findall(r"Chip area for module .*?:\s+([\d.]+)", mapped)[-1])
    delay = 10.0 - float(re.search(r"worst slack ([-\d.]+)", sta)[1])
    r2r = 10.0 - float(re.findall(r"([-\d.]+)\s+slack \((?:MET|VIOLATED)\)", sta)[-1])
    print("direct ABC" if direct else "default ABC", f"register setup {r2r:.4f} ns")
    print(f"mapped {cells} cells {area:.3f} um^2 {delay:.4f} ns "
          f"{1000/delay:.2f} MHz {ipc*1000/delay:.2f} M instructions/s (estimate)")


if __name__ == "__main__":
    for config in sys.argv[1:]:
        if config != "--direct":
            summary(config, "--direct" in sys.argv)
