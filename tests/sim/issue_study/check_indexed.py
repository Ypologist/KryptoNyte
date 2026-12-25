"""Check the exact hot sites, original retirements and both register writes."""
from collections import Counter
from hashlib import sha256
from pathlib import Path
import sys


# Each image uses a fixed loop entry. Its folded sites never take a grant,
# even with misprediction. Additional speculative grants elsewhere are legal.
# Tuple fields are signature, eligible retirement pairs, folded PC suffixes.
CASES = {
    "index_stream": ("3ac07780 00000000 00000000 00000000", 768, {0x34, 0x4c, 0x58, 0x64}),
    "index_chain": ("00003e00 00000000 00000000 00000000", 256, {0x24, 0x2c}),
    "index_edges": ("ffff8005 00008005 00000009 00000000", 2, {0x20}),
}


def check(ok, msg):
    if not ok:
        raise ValueError(msg)


def stats(path):
    return {k: int(v) for k, v in (item.split("=") for item in path.read_text().split())}


def compare(folder):
    rows = []
    for name, (signature, expected, sites) in CASES.items():
        ref = (folder / (name + ".ref")).read_bytes()
        check(" ".join(ref.decode().split()) == signature, name + " signature")
        image = sha256((folder / (name + ".elf")).read_bytes()).hexdigest()
        reference = None
        for wait in (0, 6):
            for core in ("drain", "indexed"):
                def output(ext):
                    return folder / f"{name}.{wait}.{core}.{ext}"
                check(output("sig").read_bytes() == ref, name + " Spike")
                r = stats(output("log"))
                trace = [tuple(int(x, 16) for x in line.split()[2:]) for line in
                         output("trace").read_text().splitlines()[1:]]
                if reference is None:
                    reference = trace
                check(trace == reference and len(trace) == r["retired"], name + " retirement")
                issued = Counter()
                stalled = 0
                pcs = []
                for line in output("exec").read_text().splitlines()[1:]:
                    t = line.split()
                    stalled += t[8] == "wait"
                    issued.update(int(x, 16) for x in t[4].split(",") if x != "-")
                    pcs.extend(int(x, 16) for x in t[11].rstrip(",").split(",") if x != "-")
                check(pcs == [row[0] for row in trace] and sum(issued.values()) == r["issued"], name)
                regs = [0] * 32
                eligible = folded = 0
                for i, (pc, word, rd, data) in enumerate(trace):
                    if (word & 0xfe00707f) == 0x33 and rd:
                        a, b = regs[word >> 15 & 31], regs[word >> 20 & 31]
                        check(data == (a+b) & 0xffffffff, f"lost ADD at {pc:x}")
                    if i and (word & 127) == 3:
                        prev, op, reg, value = trace[i-1]
                        match = (pc == prev+4 and (op & 0xfe00707f) == 0x33 and
                                 (op >> 15 & 31) and (op >> 20 & 31) and rd and reg and
                                 (word >> 15 & 31) == reg and word >> 20 == 0)
                        eligible += bool(match)
                        expect = core == "indexed" and pc-0x80000000 in sites
                        check((issued[pc] == 0) == expect and (not expect or (match and issued[prev])),
                              f"{name} {pc:x} grant mismatch")
                        folded += expect
                    if rd:
                        regs[rd] = data
                check(eligible == expected and folded == r.get("indexedLoads", 0) and
                      eligible == r.get("eligibleLoads", eligible) and
                      r["macros"] == len(trace)-folded, name + " counters")
                rows.append(dict(image=name, sha256=image, wait=wait, core=core,
                                 signature=signature, eligibleLoads=eligible, indexedLoads=folded,
                                 **{k: r[k] for k in ("cycles", "retired", "macros", "fetchEdges",
                                     "issued", "redirects", "forwarded", "memConflict")},
                                 waitCycles=stalled))
    return rows


if __name__ == "__main__":
    for row in compare(Path(sys.argv[1])):
        print(*(row[k] for k in ("image", "wait", "core", "retired", "eligibleLoads",
                                  "indexedLoads", "macros", "cycles", "issued")))
