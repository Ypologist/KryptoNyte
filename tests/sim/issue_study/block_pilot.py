"""Check three representative images and turn preview permission off as a control."""
import argparse
import csv
import os
from pathlib import Path
from types import SimpleNamespace

from retirement import measure, require


def main():
    p = argparse.ArgumentParser(description=__doc__)
    for key in ("build", "images", "reference", "out"):
        p.add_argument("--" + key, type=Path, required=True)
    a = p.parse_args()
    with a.reference.open() as f:
        cases = [r for r in csv.DictReader(f) if r["build"] == "o1" and
                 r["program"] in ("coremark", "dhrystone", "rv32i_bench")]
    require(len({r["program"] for r in cases}) == len(cases) == 3, "Missing pilot records")

    def run(core, subdir):
        folder = a.out / core / subdir
        folder.mkdir(parents=True, exist_ok=True)
        args = SimpleNamespace(sim=a.build / (core + "_sim"), images=a.images,
                               out=folder, probe_o1=False)
        return {r["program"]: measure(r, args) for r in cases}

    os.environ.pop("D7_NO_PEEK", None)
    pilots = {k: run(k, "pilot") for k in ("tagwatch", "tandem", "scout", "coupled")}
    os.environ["D7_NO_PEEK"] = "1"
    for k, parent in (("scout", "tagwatch"), ("coupled", "tandem")):
        for name, r in run(k, "disabled").items():
            control = pilots[parent][name]
            require(r["previews"] == r["rereads"] == 0 and all(r[f] == v for f, v in control.items()),
                    f"{name} changed with previews disabled on {k}")
            print("Matched", k, parent, name, r["cycles"])


if __name__ == "__main__":
    main()
