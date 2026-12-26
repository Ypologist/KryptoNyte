"""Measure grant recurrence and load bandwidth in a verified straight-line ROI."""
from collections import Counter
import csv
import os
import re
from pathlib import Path
import subprocess
import sys

base = Path(sys.argv[1])
nm = os.environ.get('RISCV_TOOLCHAIN_PREFIX', 'riscv64-unknown-elf-') + 'nm'
symbols = {r[2]:int(r[0], 16) for r in map(str.split, subprocess.check_output(
    [nm, base.with_suffix('.elf')], text=True).splitlines()) if len(r)==3}
wide = {"carry64", "launch64", "pulse64", "surge64", "spark64", "pivot64", "shelter64", "bridge64", "reach64", "chain64", "weave64", "splice64", "rejoin64", "crest64", "glide64", "trim64", "sprint64", "prism64", "jet64", "stride64"}
dual = wide | {"ptwin", "pslice", "pburst", "pfinish"}
rows = []
for cpu in sys.argv[2:]:
    # With 64 entries the signature store can share a clock with an
    # early read. Also run the strict two-success test with that store
    # isolated. The original binary still checks the contended case.
    mixed = cpu in wide and base.name == "cumulative"
    for wait in (0, 6, 19):
        beats, lanes = {}, {}
        grants, commits, reads = {}, {}, {}
        with open(f'{base}.{cpu}.{wait}.exec') as trace:
            columns = next(trace).split()
            for line in trace:
                words = line.split()
                if wait == 0:
                    beats[int(words[0])] = dict(zip(columns, words))
                    for i, pc in enumerate(words[4].split(',')):
                        if pc != '-':
                            lanes[int(pc, 16)] = i
                if "primary" in columns:
                    reads[int(words[0])] = (int(words[columns.index("primary")]) & 1,
                                            int(words[columns.index("secondary")]) & 1)
                for store, col in [(grants,4),(commits,11)]:
                    for s in words[col].strip(',').split(','):
                        if s != '-':
                            store.setdefault(int(s,16),[]).append(int(words[0]))
        for roi in ('integer','even','striped','cluster'):
            pcs = range(symbols[roi+'_begin'], symbols[roi+'_end'], 8 if roi=='cluster' else 4)
            if len(pcs)!=128 or not all(len(grants[pc])==len(commits[pc])==1 for pc in pcs):
                raise ValueError(f'wrong dynamic coverage in {roi}')
            launch = [grants[pc][0] for pc in pcs]
            retire = [commits[pc][0] for pc in pcs]
            hist = Counter(Counter(launch).values())
            gaps = Counter(y-x for x,y in zip(launch,launch[1:]))
            row = dict(core=cpu, wait=wait, region=roi, count=len(pcs),
                       grant_span=max(launch)-min(launch)+1, retire_span=max(retire)-min(retire)+1,
                       single=hist[1], dual=hist[2], mode=gaps.most_common(1)[0][0] if roi=='integer' else '')
            rows.append(row)
            if wait == 0:
                print(row)
                if roi == 'integer':
                    gap = 1 if cpu in wide else {
                        'paced': 4, 'pstack': 4, 'pahead': 4, 'plink': 1, 'pburst': 1, 'pfinish': 1
                    }.get(cpu, 2)
                    if gaps != Counter({gap: 127}):
                        raise ValueError(f'{cpu} unexpected RAW intervals {gaps}')
                elif cpu in dual:
                    def physical(pc, tick):
                        # The EX2 beat records the RR routing decision. An
                        # odd lane never moves. No load may share its port.
                        return lanes[pc] % 2 or int(beats[tick + 3].get("moved", 0))
                    ports = {(tick, physical(pc, tick)) for pc, tick in zip(pcs, launch)}
                    if len(ports) != len(pcs):
                        raise ValueError(f'{roi} multiple grants to one physical port')
                    if mixed:
                        retries = set()
                        for pc, tick, end in zip(pcs, launch, retire):
                            port = physical(pc, tick)
                            beat = beats[tick + 3]
                            flags = int(beat[("primary", "secondary")[port]])
                            if not flags & 16:
                                raise ValueError(f"{roi}: no EX2 beat for {pc:x}")
                            if flags & 1:
                                continue
                            # No injected waits or errors. The only denials in
                            # these ROIs are a binding transfer on port zero
                            # or missing proof with an older store at launch.
                            unknown = flags == 24
                            binding = port == 0 and beat["mem"] == "ack"
                            if not (unknown or binding):
                                raise ValueError(f"{roi}: unaccounted denial for {pc:x}")
                            ordered = beats[end]
                            if (end <= tick + 3 or end in retries or ordered["mem"] != "ack"
                                    or ordered["ordered_store"] != "0"):
                                raise ValueError(f"{roi}: missing ordered retry for {pc:x}")
                            retries.add(end)
                        print(f"{roi} ordered retries {len(retries)}")
                    else:
                        for tick, port in ports:
                            if not reads[tick + 3][port]:
                                raise ValueError(f'{roi} no port {port} response at {tick + 3}')
                        for tick, count in Counter(launch).items():
                            if sum(reads[tick + 3]) != count:
                                raise ValueError(f'{roi} grant/response mismatch at {tick}')
                    if roi == 'cluster':
                        if hist != Counter({1: 128}):
                            raise ValueError('same issue cluster granted twice')
                    elif not mixed and (hist != Counter({2: 64}) or (cpu in wide and row['grant_span'] != 64)):
                        raise ValueError('lost one of the two read grants')
                elif hist != Counter({1: 128}):
                    raise ValueError('unexpected single-port load bandwidth')
        if cpu in dual:
            log = Path(f'{base}.{cpu}.{wait}.log').read_text()
            if wait == 0 and not mixed and int(re.search(r'simultaneous=(\d+)', log)[1]) < 128:
                raise ValueError('missing concurrent physical read responses')
            if wait and not int(re.search(r'duringWait=(\d+)', log)[1]):
                raise ValueError('second port did not complete during ordered backpressure')
with open(base.with_suffix('.csv'),'w') as out:
    w = csv.DictWriter(out, list(rows[0]), lineterminator='\n')
    w.writeheader()
    w.writerows(rows)
