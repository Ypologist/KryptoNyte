"""Replay the five fixed Chapter 19 RV32I filter schedules against every block control."""
import argparse
import csv
from hashlib import sha256
import json
from pathlib import Path
import re
import struct
import subprocess
import sys

from retirement import require

BASE = 0x80000000


def schedule(mode):
    """Eight consecutive outputs in parallel. Same 1,027 samples in all three cases."""
    samples = [3 + 5 * (i % 11) for i in range(1027)]
    words, outputs = [], {}

    def alu(d, a, b, sub=False):
        words.append(51 | (d << 7) | (a << 15) | (b << 20) | (int(sub) << 30))

    def immediate(d, a, offset, op=19):
        words.append(op | (d << 7) | (a << 15) | ((offset & 4095) << 20))

    def store(v, a, offset):
        words.append(35 | (2 << 12) | ((offset & 31) << 7) | (a << 15) |
                     (v << 20) | ((offset >> 5) << 25))

    words.extend((0x800200b7, 0x80030137))
    for i in range(11):
        immediate(3 + i, 0, samples[i])
    for _ in range(3):
        immediate(0, 0, 0)
    start = 4 * len(words)
    for j in range(0, 1024, 8):
        def x(i):
            return 3 + ((j + i) % 11)
        if mode != "alu":
            for i in range(11):
                immediate(x(i), 1, i * 4, 3 | (2 << 12))
            immediate(1, 1, 32)
        for i in range(8):
            alu(14 + i, x(i + 3), x(i + 3))
        for i in range(8):
            alu(22 + i, x(i + 1), x(i + 1))
        for i in range(8):
            alu(14 + i, 14 + i, x(i + 2), True)
        for i in range(8):
            alu(22 + i, 22 + i, x(i + 1))
        for i in range(8):
            alu(14 + i, 14 + i, 22 + i)
        for i in range(8):
            alu(22 + i, x(i), x(i))
        for i in range(8):
            a, b, c, d = samples[j + i:j + i + 4]
            outputs[4 * len(words)] = (2*d - c + 3*b - 2*a) & 0xffffffff
            alu(14 + i, 14 + i, 22 + i, True)
        if mode == "store":
            for i in range(8):
                store(14 + i, 2, 4 * i)
            immediate(2, 2, 32)
    end = 4 * len(words)
    words.append(0x800400b7)
    store(21, 1, 0)
    words.append(0x6f)
    image = struct.pack(f"<{len(words)}I", *words).ljust(0x20000, b"\0")
    return image + struct.pack("<1027I", *samples), start, end, outputs


def digest(path):
    return sha256(path.read_bytes()).hexdigest()


def run(args, core, kernel):
    out = args.out / core / "fir"
    out.mkdir(exist_ok=True, parents=True)
    sim = args.build / (core + "_sim")
    label = "tag" if core == "tagwatch" else core

    def trial(name, image, host, expected, limit):
        raw, log, trace = [out / (name + ext) for ext in (".raw", ".log", ".trace")]
        cmd = [str(sim), "--bin", str(image), "--max-cycles", str(limit), "--tohost", str(host),
               "--log", str(log), "--trace", str(trace)]
        (out / (name + ".cmd")).write_text(json.dumps(cmd))
        with raw.open("wb") as f:
            subprocess.run(cmd, stdout=f, check=True)
        stats = {k: int(v) for k, v in re.findall(r"(\w+)=(-?\d+)", log.read_text())}
        require(stats["result"] == int(expected) and stats["retired"] * 28 == raw.stat().st_size, log)
        row = dict(core=label, program=name, image_sha256=digest(image), trace_sha256=digest(raw),
                   cycles=stats["cycles"], retired=stats["retired"], redirects=stats["redirects"],
                   rereads=stats.get("rereads", 0))
        return row, raw, trace

    rows = []
    for mode in ("alu", "load", "store"):
        name = "fir-" + mode
        blob, first, end, expected = schedule(mode)
        image = out / (name + ".bin")
        image.write_bytes(blob)
        r, raw, trace = trial(name, image, BASE + 0x40000, list(expected.values())[-1], 500000)
        records = [line.split() for line in trace.read_text().splitlines()[1:]]
        data = [(int(c), int(pc, 16) - BASE, int(v, 16)) for c, _, pc, _, _, v in records]
        require([(pc, v) for _, pc, v in data if pc in expected] == list(expected.items()), name)
        if mode == "store":
            stores = [(a, m, v) for _, _, _, _, a, m, v in struct.iter_unpack("<7I", raw.read_bytes())
                      if m and a != BASE + 0x40000]
            require(stores == [(BASE + 0x30000 + 4*i, 15, v)
                               for i, v in enumerate(expected.values())], "filter stores")
        a, z = (next(i for i, v in enumerate(data) if v[1] == target) for target in (first, end))
        require(data[a-1][0] < data[a][0] and data[z-1][0] < data[z][0], "tied kernel boundary")
        r.update(kernel_cycles=data[z-1][0] - data[a-1][0], kernel_retired=z-a, outputs=len(expected))
        rows.append(r)
    with (args.chapter / "products/shared.csv").open() as f:
        refs = [r for r in csv.DictReader(f) if r["isa"] == "rv32i" and r["name"] == "fir"]
    require(sorted(r["opt"] for r in refs) == ["o1", "o3"], "missing software filters")
    for ref in refs:
        folder = args.images / ref["opt"] / "fir/i"
        r, raw, trace = trial("fir-" + ref["opt"], folder / "code.bin", ref["tohost"],
                              ref["expected"], ref["limit"])
        require((r["image_sha256"], r["trace_sha256"]) == (ref["sha256"], ref["trace_sha256"]), folder)
        k = kernel(folder, trace, raw)
        require(k["kernel_retired"] == int(ref["kernel_retired"]) and k["verified_outputs"] == 1024, raw)
        r.update(kernel_cycles=k["kernel_cycles"], kernel_retired=k["kernel_retired"], outputs=1024)
        rows.append(r)
    with (out.parent / "fir.csv").open("w") as f:
        w = csv.DictWriter(f, fieldnames=rows[0], lineterminator="\n")
        w.writeheader()
        w.writerows(rows)
    return [(r["program"], r["image_sha256"], r["trace_sha256"]) for r in rows]


def main():
    p = argparse.ArgumentParser(description=__doc__)
    for key in ("products", "chapter", "images", "build", "out"):
        p.add_argument("--" + key, type=Path, required=True)
    args = p.parse_args()
    # Use the pinned public product experiment's symbol and numerical checker.
    sys.path.insert(0, str(args.products))
    from run import kernel
    reference = run(args, "tagwatch", kernel)
    for core in ("tandem", "scout", "coupled"):
        require(run(args, core, kernel) == reference, f"changed filter stream for {core}")
    print("Verified four controls and five schedules, 1,024 outputs per run")


if __name__ == "__main__":
    main()
