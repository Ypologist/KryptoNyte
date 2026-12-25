"""Check the strict-memory retirement digest and response schedule independently."""
from functools import lru_cache
from hashlib import sha256
from pathlib import Path
from struct import Struct
import sys

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "riscof"))
from issue_trace import spike_records, tohost_address, verify


@lru_cache(maxsize=None)
def reference(log, elf):
    """Convert Spike addresses and x-register commits to strict word-port records."""
    tohost = tohost_address(elf)
    regs = [0] * 32
    digest = sha256()
    record = Struct("=7I")
    loads = stores = retired = 0
    with log.open() as stream:
        def lines():
            nonlocal fields
            for line in stream:
                fields = line.split()
                yield line

        fields = []
        for pc, inst, rd, value in spike_records(lines(), tohost):
            retired += 1
            addr = mask = data = 0
            op = inst & 127
            if op in (3, 35):
                store = op == 35
                stores += store
                loads += not store
                index = fields.index("mem")
                effective = int(fields[index+1], 16)
                addr, offset = effective & ~3, effective & 3
                if store:
                    width = 1 << ((inst >> 12) & 7)
                    source = regs[(inst >> 20) & 31]
                    if source & ((1 << (8 * width)) - 1) != int(fields[index+2], 16):
                        raise ValueError(f"{log}: store disagrees with Spike rs2 at {pc:#x}")
                    mask = ((1 << width) - 1) << offset
                    # The port exposes all shifted bits. Only enabled bytes reach RAM.
                    data = (source << (8 * offset)) & 0xffffffff
            if rd:
                regs[rd] = value
            digest.update(record.pack(pc, inst, rd, value, addr, mask, data))
    return dict(trace=digest.hexdigest(), retired=retired, loads=loads, stores=stores)


def stats(folder, wait, n):
    rows = [dict(kv.split("=") for kv in line.split())
            for line in (folder / "stats.txt").read_text().splitlines()]
    total, harts = rows[0], rows[1:]
    transfers = int(total["transfers"])
    # First request waits W cycles. After each handshake i, wait i mod (W+1).
    expected = wait + sum(i % (wait + 1) for i in range(1, transfers))
    observed = sum(int(h["waits"]) for h in harts)
    if (transfers < n or len(harts) != n or observed != expected or
            sum(int(h["retired"]) for h in harts) != int(total["retired"]) or
            max(int(h["cycles"]) for h in harts) != int(total["cycles"])):
        raise ValueError(f"{folder} inconsistent totals or delays: {observed} vs {expected}")
    events = folder / "events"
    if events.exists():
        bus = [s.split()[3] for s in events.read_text().splitlines()[1:]]
        if bus.count("ack") != transfers or bus.count("wait") != expected or len(bus) != int(total["cycles"]):
            raise ValueError(f"{folder} inconsistent bus trace")
    return harts


def check(folder, h, row, log, elf):
    count = verify(folder / f"h{h}.trace", log, tohost_address(elf))
    for key, value in dict(reference(log, elf), hart=h, result=1).items():
        if row[key] != str(value):
            raise ValueError(f"{folder}/h{h} {key}: expected {value}, got {row[key]}")
    print(f"Verified {count} retirements and memory records against Spike.")


if __name__ == "__main__":
    folder, index, log, elf, wait, n = sys.argv[1:]
    rows = stats(Path(folder), int(wait), int(n))
    check(Path(folder), int(index), rows[int(index)], Path(log), Path(elf))
