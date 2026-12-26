"""Reconcile provisional load reservations, one-edge vetoes and final grants."""
from collections import defaultdict
from pathlib import Path
import os
import subprocess
import sys


def verify(out):
    nm = os.environ.get("RISCV_TOOLCHAIN_PREFIX", "riscv64-unknown-elf-") + "nm"
    rows = subprocess.check_output([nm, out/"probe.elf"], text=True).splitlines()
    start, = [int(r.split()[0], 16) for r in rows if r.endswith(" chains")]
    words = [0x13572468, 0x24681357, 0x10203047, 9*0x12345, 0x0667aa44,
             0x13572468+0x24681357+1, 0x13572468 ^ 0x24681357]
    if [int(t, 16) for t in (out/"probe.ref").read_text().split()] != words:
        raise ValueError("unexpected reference signature")
    for wait, ordered in ((w, o) for w in (0, 6, 19) for o in (0, 1)):
        path = out / f"wait{wait}.ordered{ordered}.exec"
        slots = range(start, start+32, 4)
        grants, retire = defaultdict(list), defaultdict(list)
        prior = {}
        canceled = 0
        with path.open() as trace:
            columns = next(trace).split()
            for line in trace:
                r = dict(zip(columns, line.split(), strict=True))
                t, mask = int(r["cycle"]), int(r["retry_previous"])
                for lane in range(4):
                    if mask >> lane & 1:
                        pc = prior[lane]
                        if grants[pc].pop() != t-1:
                            raise ValueError("veto did not match the preceding issue")
                        canceled += pc in slots
                prior = {i: int(s, 16) for i,s in enumerate(r["issue_pcs"].split(",")) if s != "-"}
                for pc in prior.values():
                    grants[pc].append(t)
                for pc in r["retire_pcs"].strip(",").split(","):
                    if pc != "-":
                        retire[int(pc, 16)].append(t)
        if any(len(grants[p]) != 1 or len(retire[p]) != 1 or
               grants[p][0] >= retire[p][0] for p in slots):
            raise ValueError("nonunique final grant or retirement")
        gaps = [grants[p][0]-grants[p-8][0] for p in slots[2:]]
        print(path.stem, "dependent intervals", gaps, "retries", canceled)
        if ordered and not canceled:
            raise ValueError("ordered-only run did not cancel a reservation")
        # The final odd-port grant can lose to the independent loads
        # after the chains. The first three pairs must overlap exactly.
        if not wait and not ordered and (canceled or gaps[:5] != [2]*5 or gaps[5] < 2
                or grants[start] != grants[start+4]):
            raise ValueError("expected bypassed pointer chains")


if __name__ == "__main__":
    verify(Path(sys.argv[1]))
