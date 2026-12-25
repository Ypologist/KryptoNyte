"""Count linked patterns and dynamically adjacent calls in verified D7 retirement data."""
import argparse
from concurrent.futures import ThreadPoolExecutor
import csv
import hashlib
import json
import os
from pathlib import Path
import struct
import subprocess
import tempfile


def call_kind(first, second):
    """A same-link-register pair. The caller also checks adjacent PCs."""
    link = (first >> 7) & 31
    if (first & 127) not in (0x17, 0x37) or link not in (1, 5):
        return None
    if (second & 0xfffff) != (link << 15 | link << 7 | 0x67):
        return None
    return "auipc" if (first & 127) == 0x17 else "lui"


def far_skip(branch, upper, jump):
    # B immediate +12, legal conditional branch, matching nonzero AUIPC base.
    # Include non-linking jumps (rd=x0), even though these cannot be fused here.
    return ((branch & 0xfe000fff) == 0x663 and (branch >> 12 & 7) not in (2, 3)
            and upper & 127 == 0x17 and (jump & 0x707f) == 0x67
            and (upper >> 7 & 31) == (jump >> 15 & 31) != 0)


def census(records):
    pp, p, prevpc = 0, 0, -8
    counts = dict(lui=0, auipc=0, far=0, jalLink=0, jalr=0, cross16=0)
    for pc, inst in records:
        if pc != prevpc + 4:
            pp, p = 0, 0
        opcode = inst & 127
        if opcode == 0x67 and not (inst & 0x7000):
            counts["jalr"] += 1
            kind = call_kind(p, inst)
            if kind:
                counts[kind] += 1
                counts["cross16"] += not (pc & 15)
            counts["far"] += far_skip(pp, p, inst)
        elif opcode == 0x6f and (inst >> 7 & 31) in (1, 5):
            counts["jalLink"] += 1
        pp, p, prevpc = p, inst, pc
    return counts


def scan(name, info, control, binary, stream):
    data = binary.read_bytes()
    if hashlib.sha256(data).hexdigest() != info["sha256"]:
        raise ValueError(f"{name} image mismatch")
    # Include even non-executable sections. Zero is conclusive. A positive
    # hit in raw data needs an executable section or dynamic confirmation.
    static = census((i, struct.unpack_from("<I", data, i)[0]) for i in range(0, len(data)-3, 4))
    record = struct.Struct("<II20x")
    digest = hashlib.sha256()
    length = 0

    def blocks():
        nonlocal length
        while block := stream.read(record.size * 32768):
            digest.update(block)
            length += len(block)
            yield from record.iter_unpack(block)

    dynamic = census(blocks())
    if length != record.size * info["retired"] or digest.hexdigest() != control["trace"]:
        raise ValueError(f"{name} incomplete or different architectural stream")
    return dict(name=name, retired=info["retired"], trace=control["trace"],
                staticLui=static["lui"], staticAuipc=static["auipc"], staticFar=static["far"],
                **dynamic)


def main():
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("out", type=Path)
    ap.add_argument("--build", type=Path, default=Path(__file__).resolve().parents[1] / "build")
    ap.add_argument("--saved", type=Path, help="optional directory with original <image>.raw streams")
    ap.add_argument("--jobs", type=int, default=4)
    args = ap.parse_args()
    study = args.build / "study"
    manifest = json.loads((study / "manifest.json").read_text())
    baseline = json.loads((study / "drain.json").read_text())
    if len(manifest) != 22 or set(baseline) != set(manifest):
        raise ValueError("Need all 22 D7 references")

    def run(name):
        image = (Path(os.environ["BOOK"]) / "src/test/resources/benchmark"
                 if name == "rv32i_bench" else study) / (name + ".bin")
        m = manifest[name]
        if args.saved:
            with (args.saved / (name + ".raw")).open("rb") as stream:
                return scan(name, m, baseline[name], image, stream)
        with tempfile.TemporaryDirectory() as tmp:
            log = Path(tmp) / "run.log"
            cmd = [args.build / "drain_sim", "--bin", image, "--log", log,
                   "--tohost", str(m["tohost"]), "--max-cycles", str(m["limit"])]
            with subprocess.Popen(cmd, stdout=subprocess.PIPE) as sim:
                row = scan(name, m, baseline[name], image, sim.stdout)
                if sim.wait():
                    raise RuntimeError(name)
            stats = {k: int(v) for k, v in (x.split("=") for x in log.read_text().split())}
            if stats["result"] != m["expected"] or stats["cycles"] != baseline[name]["cycles"]:
                raise ValueError(f"{name} D7 result or cycles changed")
            return row

    with ThreadPoolExecutor(args.jobs) as pool:
        rows = list(pool.map(run, sorted(manifest, key=lambda n: -manifest[n]["retired"])))
    with args.out.open("w", newline="") as f:
        writer = csv.DictWriter(f, fieldnames=rows[0], lineterminator="\n")
        writer.writeheader()
        writer.writerows(sorted(rows, key=lambda r: r["name"]))
    print({k: sum(r[k] for r in rows) for k in rows[0] if k not in ("name", "trace")})


if __name__ == "__main__":
    main()
