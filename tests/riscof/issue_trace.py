"""Compare architectural retirement with Spike through the first tohost store."""
from itertools import zip_longest
from pathlib import Path
import os
import subprocess
import sys


def tohost_address(elf):
    nm = os.environ.get("RISCV_PREFIX", "riscv64-unknown-elf-") + "nm"
    listing = subprocess.check_output([nm, elf], text=True)
    return next(int(line.split()[0], 16) for line in listing.splitlines() if line.endswith(" tohost"))


def spike_records(log, tohost):
    # Drop the simulator boot ROM. Spike can execute the polling loop after
    # the terminal store before the host samples it, so stop at the store.
    started = False
    for line in log:
        parts = line.split()
        if not parts or parts[0] != "core":
            continue
        pc = int(parts[3], 16)
        if not started and pc != 0x80000000:
            continue
        started = True
        inst = int(parts[4].strip("()"), 16)
        rd, data = 0, 0
        if len(parts) > 5 and parts[5].startswith("x"):
            rd, data = int(parts[5][1:]), int(parts[6], 16)
        yield (pc, inst, rd, data)
        if (inst & 0x7f) == 0x23 and int(parts[6], 16) == tohost and int(parts[7], 16):
            return
    raise ValueError("No terminating store in Spike log")


def verify(trace, log, tohost):
    with Path(trace).open() as dut, Path(log).open() as reference:
        if dut.readline().split() != ["cycle", "slot", "pc", "inst", "rd", "data"]:
            raise ValueError(f"Bad retirement trace header in {trace}")
        rows = (tuple(int(x, 16) for x in line.split()[2:]) for line in dut)
        count = 0
        for count, (got, want) in enumerate(zip_longest(rows, spike_records(reference, tohost)), 1):
            if got != want:
                raise ValueError(f"{trace}, retirement {count}, DUT {got}, Spike {want}")
        return count


if __name__ == "__main__":
    trace, log, elf = sys.argv[1:]
    print(f"Verified {verify(trace, log, tohost_address(elf))} retirements against Spike.")
