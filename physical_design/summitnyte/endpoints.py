#!/usr/bin/env python3
"""Group mapped capture flops by original Chisel names for a matched replay."""
from pathlib import Path
import re
import json
from argparse import ArgumentParser

p = ArgumentParser()
p.add_argument('mapping', type=Path)
p.add_argument('out', type=Path)
a = p.parse_args()
registers = json.loads((a.mapping/'registers.json').read_text())
groups = {
    'fetch': r'engine\.BlockSupply',
    'rename': r'engine\.(rat|Queue)',
    'execute': r'engine\.(values|addresses|nextPc|complete|bypass)',
    'integer': r'engine\.ComplexPipe',
    'retire': r'control\.(pc|x_)',
    'window': r'engine\.(head|tail|rows|branches|memories|live|active|precise)',
    'assist': r'control\.fp_',
    'floating': r'engine\.FmaPipe',
}
a.out.mkdir(exist_ok=True,parents=True)
for name, pattern in groups.items():
    cells = [key for key, val in registers.items() if re.match(pattern,val)]
    if cells:
        print(name, len(cells), flush=True)
        (a.out / (name+'.cells')).write_text(' '.join(cells))
