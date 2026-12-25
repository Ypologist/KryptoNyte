"""Require the paired PC, register and issue semantics of the directed call experiments."""
import csv
import hashlib
from pathlib import Path
import sys
from call_census import census, call_kind


def grant_audit(path, records):
    # A JALR at the same PC can have wrong-path grants before an earlier
    # redirect. Check the surviving interval for every dynamic pair.
    grants = set()
    stream = []
    issue_count = 0
    with path.open() as exec_log:
        next(exec_log)
        for line in exec_log:
            fields = line.split()
            if fields[10] == "1":
                grants.clear()
            issued = [int(pc, 16) for pc in fields[4].split(",") if pc != "-"]
            issue_count += len(issued)
            grants.update(issued)
            for pc in fields[11].strip(",").split(","):
                if pc != "-":
                    stream.append((int(fields[0]), int(pc, 16), int(pc, 16) in grants))
    if [pc for _, pc, _ in stream] != [r[0] for r in records]:
        raise ValueError(f"{path} execution and retirement logs disagree")
    folded = 0
    for i, (_, pc, seen) in enumerate(stream):
        if seen:
            continue
        if (not i or stream[i-1] != (stream[i][0], pc-4, True)
                or not call_kind(records[i-1][1], records[i][1])):
            raise ValueError(f"{path} unissued non-member {pc:x}")
        folded += 1
    return folded, issue_count


def compare(folder, models=("drain", "fusion", "fusion2")):
    rows = []
    for name, counts in (("pairs", (4, 2, 5)), ("no-relax", (512, 512, 1024)),
                         ("relax", (512, 0, 512))):
        control = None
        image = hashlib.sha256((folder / f"{name}.elf").read_bytes()).hexdigest()
        for wait in (0, 6):
            for model in models:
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
                expected = counts[2] if model != "drain" else 0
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
                # For link_pairs.S five of six dynamic candidates fit a packet.
                # The +0xac producer and +0xb0 JALR must issue separately.
                folded, issued = grant_audit(Path(f"{f}.exec"), arch)
                if folded != expected or issued != log["issued"]:
                    raise ValueError(f"{f} unexpected surviving grant counts {folded}, {issued}")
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
