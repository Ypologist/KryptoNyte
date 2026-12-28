#!/usr/bin/env python3
"""Run one mapped-RVT-TT comparison point with explicit tool and input identities."""
import argparse
from hashlib import sha256
import json
import os
from pathlib import Path
import re
import shutil
import subprocess

import report
from library import VIEWS

HERE = Path(__file__).resolve().parent
SCRIPTS = ("core.abc", "core.sdc", "load.constr", "map.sh", "sta.sh",
           "mapped.tcl", "registers.py")


def digest(path):
    h = sha256()
    with path.open("rb") as stream:
        for block in iter(lambda: stream.read(1024 * 1024), b""):
            h.update(block)
    return h.hexdigest()


def fingerprint(files):
    """Same digest as LC_ALL=C sort -k2 over sha256sum *.sv."""
    return sha256("".join(f"{h}  {f}\n" for f, h in sorted(files.items())).encode()).hexdigest()


def rtl_ids(rtl):
    files = {p.name: digest(p) for p in rtl.glob("*.sv")}
    report.require(files, f"No SystemVerilog inputs under {rtl}")
    return files


def checked_row(folder, lib, lef, view):
    """Validate the mapped run before deriving a clock from setup slack."""
    netlist = digest(folder / "netlist.v")
    report.require((folder / "netlist.sha256").read_text().split() == [netlist, "netlist.v"],
                   f"Changed netlist in {folder}")
    log = (folder / "sta.log").read_text()
    report.require(" time 1ps" in log and " capacitance 1fF" in log, "Unexpected STA units")
    report.require(not re.search(r"^Error", log, re.M), "STA error")
    t = report.row(folder, report.areas(lib, lef, view), {})
    for boundary in ("r2r", "overall"):
        report.require(t[boundary] > 0, f"Invalid period on {boundary}")
    return {
        "netlist_sha256": netlist,
        "standard_cells": t["cells"], "flops": t["flops"], "area_um2": t["um2"],
        "electrical_violations": t["electrical"], "minimum_hold_slack_ps": t["hold"],
        "r2r_ps": t["r2r"], "r2r_MHz": round(1e6 / t["r2r"], 6),
        "interface_ps": max(t.get(k, 0) for k in ("inputs", "outputs", "through")),
        "all_ps": t["overall"], "all_MHz": round(1e6 / t["overall"], 6),
        "r2r_path": [t["r2r_from"], t["r2r_to"]],
        "all_path": [t["overall_from"], t["overall_to"]],
    }


def run(args):
    lib = Path(os.environ["ASAP7_LIB"])
    output = Path(os.environ["ASAP7_OUT"])
    abc = Path(os.environ["ASAP7_ABC"])
    if not all(p.is_absolute() for p in (lib, output, abc)):
        raise ValueError("ASAP7_LIB, ASAP7_OUT and ASAP7_ABC must be absolute")
    if not re.fullmatch("[a-z0-9]+", args.name):
        raise ValueError("Use a lowercase alphanumeric name for a new run")
    rtl = args.rtl.absolute()
    inputs = rtl_ids(rtl)
    sha = fingerprint(inputs)
    report.require(sha == args.sha256, f"Expected {args.sha256}, saw {sha} in {rtl}")
    report.areas(lib, args.lef, args.view)
    files = {"yosys": Path(shutil.which("yosys") or "yosys"),
             "abc": abc, "sta": Path(shutil.which("sta") or "sta"),
             "liberty": lib, "lef": args.lef}
    files.update({p: HERE / p for p in SCRIPTS})
    hashes = {k: digest(p) for k, p in files.items()}
    folder = output / args.name
    folder.mkdir(parents=True, exist_ok=False)
    receipt = {"design": args.top, "rtl_sha256": sha, "view": args.view, "sha256": hashes}
    (folder / "input.json").write_text(json.dumps(receipt, indent=2) + "\n")
    subprocess.run(["bash", HERE / "map.sh", args.name, args.top, rtl], check=True)
    report.require((folder / "abc.sha256").read_text().split()[0] == hashes["abc"],
                   "ABC identity changed")
    measured = {s.split("  ", 1)[1]: s[:64]
                for s in (folder / "rtl.sha256").read_text().splitlines()}
    report.require(measured == inputs, "Mapper used different RTL")
    subprocess.run(["bash", HERE / "sta.sh", folder], check=True)
    receipt["mapped_tt"] = checked_row(folder, lib, args.lef, args.view)
    report.require(hashes == {k: digest(p) for k, p in files.items()} and rtl_ids(rtl) == inputs,
                   "Input file changed mid-run")
    (folder / "receipt.json").write_text(json.dumps(receipt, indent=2) + "\n")
    print(json.dumps(receipt["mapped_tt"], indent=2))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("name")
    parser.add_argument("top")
    parser.add_argument("rtl", type=Path)
    parser.add_argument("--sha256", required=True, help="independently recorded raw RTL fingerprint")
    parser.add_argument("--lef", required=True, type=Path, help="RVT cell LEF")
    parser.add_argument("--view", choices=VIEWS, default="core")
    run(parser.parse_args())
