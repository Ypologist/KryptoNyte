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
rows = []
for cpu in sys.argv[2:]:
    for wait in (0, 6, 19):
        grants, commits, reads = {}, {}, {}
        with open(f'{base}.{cpu}.{wait}.exec') as trace:
            columns = next(trace).split()
            for line in trace:
                words = line.split()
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
                    gap = {'paced': 4, 'pstack': 4, 'pahead': 4, 'plink': 1, 'pburst': 1, 'pfinish': 1, 'carry64': 1, 'launch64': 1}.get(cpu, 2)
                    if gaps != Counter({gap: 127}):
                        raise ValueError(f'{cpu} unexpected RAW intervals {gaps}')
                elif cpu in ('ptwin', 'pslice', 'pburst', 'pfinish', 'carry64', 'launch64'):
                    # Compare every load-grant clock to the two physical
                    # EX2 handshakes, three clocks later. These regions
                    # have no wrong-path loads or binding transfers.
                    for tick, count in Counter(launch).items():
                        if sum(reads[tick + 3]) != count:
                            raise ValueError(f'{roi} grant/response mismatch at {tick}')
                    if roi == 'cluster':
                        if hist != Counter({1: 128}):
                            raise ValueError('same issue cluster granted twice')
                    elif hist != Counter({2: 64}):
                        raise ValueError('lost one of the two read grants')
                elif hist != Counter({1: 128}):
                    raise ValueError('unexpected single-port load bandwidth')
        if cpu in ('ptwin', 'pslice', 'pburst', 'pfinish', 'carry64', 'launch64'):
            log = Path(f'{base}.{cpu}.{wait}.log').read_text()
            if wait == 0 and int(re.search(r'simultaneous=(\d+)', log)[1]) < 128:
                raise ValueError('missing concurrent physical read responses')
            if wait and not int(re.search(r'duringWait=(\d+)', log)[1]):
                raise ValueError('second port did not complete during ordered backpressure')
with open(base.with_suffix('.csv'),'w') as out:
    w = csv.DictWriter(out, list(rows[0]), lineterminator='\n')
    w.writeheader()
    w.writerows(rows)
