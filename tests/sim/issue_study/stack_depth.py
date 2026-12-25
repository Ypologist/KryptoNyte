"""Measure link-hint nesting and reconcile the depth-eight stack with the BTB replay."""
import argparse
import csv
import hashlib
import io
from pathlib import Path
import subprocess

from btb_profile import read, require, write


def main():
    p = argparse.ArgumentParser(description=__doc__)
    for k in ("binary", "manifest", "reference", "profile", "out"):
        p.add_argument("--" + k, type=Path, required=True)
    a = p.parse_args()
    def index(rows):
        rows = [r for r in rows if r["build"] in ("o1", "o3")]
        data = {(r["build"], r["program"]): r for r in rows}
        require(len(rows) == len(data) == 43, "cohort")
        return data
    refs = index(read(a.reference))
    paths = index(read(a.manifest))
    stack = index([r for r in read(a.profile / "ras.csv") if r["depth"] == "8"])
    require(refs.keys() == stack.keys() == paths.keys(), "different images")
    rows = []
    for key, ref in sorted(refs.items()):
        with Path(paths[key]["path"]).open("rb") as f:
            require(hashlib.file_digest(f, "sha256").hexdigest() == ref["trace_sha256"], key)
            f.seek(0)
            text = subprocess.check_output([a.binary], stdin=f, text=True)
        hist = list(csv.DictReader(io.StringIO(text)))
        require([int(r["depth"]) for r in hist] == list(range(len(hist))), key)
        def count(name):
            return sum(int(r[name]) for r in hist)
        require(count("instructions") == int(ref["retired"]), key)
        for field, expected in (("returns", "returns"), ("empty8", "empty"), ("correct8", "correct")):
            require(count(field) == int(stack[key][expected]), (key, field))
        rows.extend(dict(build=key[0], program=key[1], **r) for r in hist)
        print(*key, len(hist)-1, count("returns"), count("overflow8"), count("empty8"), flush=True)
    write(a.out, rows)


if __name__ == "__main__":
    main()
