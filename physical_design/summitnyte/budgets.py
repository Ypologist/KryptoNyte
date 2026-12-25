#!/usr/bin/env python3
"""Export register-to-register setup budgets. All times in ps."""
from argparse import ArgumentParser
from pathlib import Path
import re
import json
import csv
import sys

p = ArgumentParser()
p.add_argument('mapping',type=Path)
p.add_argument('groups',type=Path)
opt = p.parse_args()
db = json.loads((opt.mapping/'registers.json').read_text())
log = (opt.mapping/'sta.log').read_text()
assert 'Analysis complete' in log and ' time 1ps' in log
out = csv.writer(sys.stdout,lineterminator='\n')
out.writerow('capture_group launch capture cq_ps logic_ps setup_ps period_ps max_fanout'.split())
for file in sorted(opt.groups.glob('*.rpt')):
    s = file.read_text()
    start = re.search(r'Startpoint: (\S+)',s)[1]
    end = re.search(r'Endpoint: (\S+)',s)[1]
    period = 1000 - float(re.search(r'(-?[\d.]+)\s+slack \(',s)[1])
    arrival = float(re.search(r'([\d.]+)\s+data arrival time',s)[1])
    delays = re.findall(r'^\s*(\d+)\s+[\d.]+\s+[\d.]+\s+([-\d.]+)\s+[\d.]+\s+[\^v]\s+',s,re.M)
    cq = float(delays[0][1])
    fan = max(int(f) for f,_ in delays)
    setup = -float(re.search(r'(-?[\d.]+)\s+[\d.]+\s+library setup time',s)[1])
    assert abs(period-arrival-setup)<0.001
    out.writerow([file.stem,db[start],db[end],
                  *[f'{v:.4f}' for v in [cq, arrival-cq, setup, period]],fan])
