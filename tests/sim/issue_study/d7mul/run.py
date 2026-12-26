"""Checked D7 products and same-work software references. Keep the simulator logs off-tree."""
import argparse
from concurrent.futures import ThreadPoolExecutor, as_completed
import csv
import json
import os
from pathlib import Path
import re
import struct
import subprocess as sp

from elftools.elf.elffile import ELFFile
from build import ISA, require, sha


def symbols(elf):
    if not elf.is_file():
        return {}
    with elf.open("rb") as f:
        return {s.name: (s["st_value"], s["st_size"])
                for s in ELFFile(f).get_section_by_name(".symtab").iter_symbols()
                if s.name and s["st_size"]}


def profile(folder, variant, metadata, count):
    """Count actual visits inside integer multiply helpers. Do not include FP helpers."""
    symbols_by_name = symbols(folder / "code.elf")
    lo, size = symbols_by_name.get("__mulsi3", (0, 0))
    if metadata["opt"] == "archive" and variant == "i":
        lo, size = 0x80000140, 36
    di, length = symbols_by_name.get("__muldi3", (0, 0))
    visits = {int(k): int(v) for k, v in (l.split() for l in count.read_text().splitlines())}
    require(sum(visits.values()) == metadata["retired"], count)
    code = (folder / "code.bin").read_bytes()
    fields = dict(mulsi=0, muldi=0, helper_cond=0, helper_jumps=0, hw_mul=0,
                  hw_mulh=0, hw_mulhsu=0, hw_mulhu=0, branches=0, jumps=0, loads=0, stores=0)
    for pc, n in visits.items():
        word, = struct.unpack_from("<I", code, pc - 0x80000000)
        op = word & 127
        si, wide = lo <= pc < lo + size, di <= pc < di + length
        require(not (si and wide), pc)
        fields["mulsi"] += n * si
        fields["muldi"] += n * wide
        fields["helper_cond"] += n * (si or wide) * (op == 99)
        fields["helper_jumps"] += n * (si or wide) * (op in (103, 111))
        fields["branches"] += n * (op == 99)
        fields["jumps"] += n * (op in (103, 111))
        fields["loads"] += n * (op == 3)
        fields["stores"] += n * (op == 35)
        if op == 51 and word >> 25 == 1:
            require(variant == "z" and not word & 0x4000, (pc, word))
            fields[("hw_mul", "hw_mulh", "hw_mulhsu", "hw_mulhu")[word >> 12 & 3]] += n
    return fields


def kernel(folder, trace, raw, *, adjacent=False):
    """Use the same caller-exclusive, return-inclusive interval on all cores.

    A cross-row commit may place the first kernel instruction beside its
    call or the first caller instruction beside the return. Split the
    instruction count by PC and slot without adding a fractional clock.
    """
    names = symbols(folder / "code.elf")
    start = names["fir"][0]
    first, stop, back, last = None, None, None, 0
    shared_entry = shared_return = False
    n = calls = branches = products = 0
    lo, size = names.get("__mulsi3", (0, 0))
    with trace.open() as f:
        next(f)
        for line in f:
            cyc, lane, ip, word, rd, value = line.split()
            pc, w = int(ip, 16), int(word, 16)
            if first is None:
                if pc == start:
                    require(back and int(cyc) >= last, line)
                    first = last  # Exclude the caller's retirement edge.
                    shared_entry = int(cyc) == first
                    require(not shared_entry or (adjacent and int(lane) > 0), "ambiguous entry edge")
                else:
                    last = int(cyc)
                    back = int(value, 16) if rd == "1" else None
                    continue
            if pc == back:
                shared_return = int(cyc) == last
                require(int(cyc) > last or (shared_return and adjacent and int(lane) > 0),
                        "ambiguous return edge")
                stop = last
                break
            last = int(cyc)
            n += 1
            calls += lo <= pc < lo + size
            branches += (w & 127) == 99
            products += (w & 0xfe00707f) == 0x02000033
    require(first and stop, trace)
    y, size = names["y"]
    values = [(a, m, d) for _, _, _, _, a, m, d in struct.iter_unpack("<7I", raw.read_bytes())
              if m and y <= a < y + size]
    xs = [3 + 5 * (i % 11) for i in range(1027)]
    expected = [2*xs[i+3] - xs[i+2] + 3*xs[i+1] - 2*xs[i] for i in range(1024)]
    require(values == [(y + 4*i, 15, v & 0xffffffff) for i, v in enumerate(expected)], "FIR stores")
    extra = dict(shared_entry=int(shared_entry), shared_return=int(shared_return)) if adjacent else {}
    return dict(**extra, kernel_start_exclusive=first, kernel_end=stop, kernel_cycles=stop-first,
                kernel_retired=n, kernel_mulsi=calls, kernel_branches=branches,
                kernel_mul=products, verified_outputs=len(values))


def measure(folder, args, reference):
    metadata = json.loads((folder / "build.json").read_text())
    name, opt, kind = metadata["name"], metadata["opt"], folder.name
    img, stats = folder / "code.bin", folder / "rtl.log"
    require(sha(img) == metadata["sha256"] and ISA[kind] == metadata["isa"], folder)
    raw, trace = folder / "rtl.raw", folder / "retirements"
    host, goal = map(str, (metadata["tohost"], metadata["expected"]))
    old = None
    if kind == "i" and name != "fir" and args.archives:
        # The full historical hashes are mandatory. No simulated times are inferred.
        key = ("o1", "rv32i_bench") if opt == "archive" else (opt, name)
        old = reference[key]
        raw = (args.archives[0] / (key[1] + ".raw") if key[0] == "o1" else
               args.archives[1] / (key[1] + ".issue1.raw"))
        require(sha(raw) == old["trace_sha256"] and sha(img) == old["image_sha256"], raw)
        values = dict(result=int(old["expected"]), branches=int(old["dbr"]),
                      jumps=int(old["djal"]) + int(old["djalr"]), loads=int(old["dloads"]),
                      stores=int(old["dstores"]))
        for field in ("cycles", "retired", "issued", "redirects", "robFull", "memConflict"):
            values[field] = int(old[field])
    else:
        if not (args.existing and stats.is_file() and raw.is_file()):
            cmd = [args.control if kind == "i" else args.dut, "--bin", img, "--tohost", host,
                   "--max-cycles", str(metadata["limit"]), "--log", stats]
            if name == "fir" or (name == "dsp" and kind == "z"):
                cmd.extend(["--trace", trace])
            with raw.open("wb") as out:
                sp.run(cmd, check=True, stdout=out, env=dict(os.environ, D7_CALL_COUNTS="1"))
        values = {k: int(v) for k, v in re.findall(r"(\w+)=(-?\d+)", stats.read_text())}
        groups = [values[f"group{i}"] for i in range(5)]
        require(sum(groups) == values["cycles"] and
                sum(i * n for i, n in enumerate(groups)) == values["retired"], stats)
    require(values["result"] == metadata["expected"] and
            values["retired"] == metadata["retired"] and
            raw.stat().st_size == 28 * metadata["retired"], folder)
    freq = folder / "frequencies"
    checked = int(sp.check_output([args.checker, img, raw, host, goal, kind, freq]))
    require(checked == values["retired"], raw)
    fields = profile(folder, kind, metadata, freq)
    for k in ("branches", "jumps", "loads", "stores"):
        require(fields[k] == values[k], (folder, k))
    fields.update(metadata, trace_sha256=sha(raw))
    for k in ("cycles", "issued", "redirects", "robFull", "memConflict"):
        fields[k] = values[k]
    if name == "fir":
        fields.update(kernel(folder, trace, raw))
    (folder / "verified.json").write_text(json.dumps(fields, indent=2) + "\n")
    print("PASS", opt, name, kind, checked, fields["cycles"], flush=True)
    return fields


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for k in ("chapter", "out", "control", "dut", "checker"):
        parser.add_argument(k, type=Path)
    parser.add_argument("set", choices=("fir", "archive", "suite"))
    parser.add_argument("--archives", nargs=2, type=Path, metavar=("ORIGINAL", "O3"))
    parser.add_argument("--existing", action="store_true", help="recheck saved raw traces")
    parser.add_argument("--jobs", type=int, default=2)
    args = parser.parse_args()
    with (args.chapter / "observations.csv").open() as f:
        ref = {(r["build"], r["program"]): r for r in csv.DictReader(f)}
    programs = {"suite": [(o, n) for o, n in ref if o in ("o1", "o3") and n != "rv32i_bench"],
                "fir": [("o1", "fir"), ("o3", "fir")], "archive": [("archive", "dsp")]}[args.set]
    require(len(programs) == {"suite": 42, "fir": 2, "archive": 1}[args.set], programs)
    folders = [args.out / o / n / k for o, n in programs for k in ("i", "z")]
    folders.sort(key=lambda p: -json.loads((p / "build.json").read_text())["retired"])
    with ThreadPoolExecutor(args.jobs) as pool:
        rows = [f.result() for f in as_completed(pool.submit(measure, p, args, ref) for p in folders)]
    rows.sort(key=lambda r: (r["opt"], r["name"], r["isa"]))
    with (args.out / (args.set + ".csv")).open("w", newline="") as out:
        w = csv.DictWriter(out, rows[0], lineterminator="\n")
        w.writeheader()
        w.writerows(rows)


if __name__ == "__main__":
    main()
