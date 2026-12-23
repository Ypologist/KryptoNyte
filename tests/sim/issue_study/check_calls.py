"""Require the paired PC, register and issue semantics of the directed call experiments."""
import csv
import hashlib
from pathlib import Path
import sys
from call_census import census, call_kind


def compare(folder):
    rows = []
    for name, counts in (("pairs", (4, 2, 5)), ("no-relax", (512, 512, 1024)),
                         ("relax", (512, 0, 512))):
        control = None
        image = hashlib.sha256((folder / f"{name}.elf").read_bytes()).hexdigest()
        for wait in (0, 6):
            for model in ("drain", "fusion"):
                f = folder / f"{name}.{wait}.{model}"
                log = {k: int(v) for k, v in (item.split("=") for item in
                       Path(f"{f}.log").read_text().split())}
                events = Path(f"{f}.trace").read_text().splitlines()[1:]
                arch = [tuple(int(x, 16) for x in line.split()[2:]) for line in events]
                if control is None:
                    control = arch
                if arch != control or len(arch) != log["retired"]:
                    raise ValueError(f"{f} architectural records changed")
                dynamic = census((pc, inst) for pc, inst, _, _ in arch)
                expected = counts[2] if model == "fusion" else 0
                if ((dynamic["lui"], dynamic["auipc"]) != counts[:2] or
                        log["fusedCalls"] != expected or log["macros"] != len(arch) - expected):
                    raise ValueError(f"{f} bad pair or macro counts")
                for j in range(1, len(arch)):
                    pc, inst, rd, link = arch[j]
                    addr, upper, dest, value = arch[j-1]
                    if pc != addr + 4 or not call_kind(upper, inst):
                        continue
                    want = ((addr if upper & 127 == 0x17 else 0) + (upper & ~4095)) & 0xffffffff
                    if rd != dest or value != want or link != pc+4:
                        raise ValueError(f"{f} lost intermediate state at {addr:x}")
                if name == "pairs":
                    # A PC can have wrong-path grants before an older JALR
                    # redirects. Restrict each check to its surviving fetch.
                    # This fixture never revisits a PC on the correct path.
                    grants, pcs = set(), set()
                    for line in Path(f"{f}.exec").read_text().splitlines()[1:]:
                        fields = line.split()
                        if fields[10] == "1":
                            grants.clear()
                        grants.update(int(pc, 16) for pc in fields[4].split(",") if pc != "-")
                        pcs.update(int(pc, 16) for pc in fields[11].strip(",").split(",")
                                   if pc != "-" and int(pc, 16) in grants)
                    for off in (0x6c, 0x8c, 0xb0, 0x14, 0x28, 0x3c, 0x50, 0xac, 0xc8):
                        if 0x80000000+off not in pcs:
                            raise ValueError(f"{f} missing grant at +{off:x}")
                    for off in (0x18, 0x2c, 0x40, 0x54, 0xcc):
                        if (0x80000000+off in pcs) != (model == "drain"):
                            raise ValueError(f"{f} incorrect JALR grant at +{off:x}")
                rows.append(dict(image=name, sha256=image, wait=wait, core=model, **dynamic,
                                 **{k: log[k] for k in ("cycles", "retired", "macros", "fusedCalls",
                                     "fetchEdges", "issued", "redirects", "allocations")}))
    return rows


if __name__ == "__main__":
    root = Path(sys.argv[1])
    results = compare(root)
    with (root / "calls.csv").open("w", newline="") as f:
        writer = csv.DictWriter(f, fieldnames=results[0], lineterminator="\n")
        writer.writeheader()
        writer.writerows(results)
    print(f"Verified {len(results)} directed runs and two links of one object.")
