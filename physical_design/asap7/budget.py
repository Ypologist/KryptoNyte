#!/usr/bin/env python3
"""Report worst R2R to each disjoint register family. Never change the SDC."""
import argparse
import csv
import json
import os
from pathlib import Path
import re
import subprocess

SCALAR = dict(fetch="fetchPc", decode="d packetPc filled", operands="x xv forwardA forwardB",
              memory="m mv", rf="registers", trap="trap halted")
WINDOW = dict(fetch="pc fPc fMask fWord fTaken", predictor="counters",
              decode="d dMask", rename="renameOps renameMask choices srcA srcB",
              map="free speculative freeCount", dispatch="dispatch dispatchMask advanced",
              queue="queues queue", pending="pending", grants="read reading",
              operands="a b x executing", results="results atWb wbValid",
              write="data enables", file="prf", scoreboard="busy", rob="completion complete live",
              head="head tail count lastStore", snapshot="rowsRead ready",
              commit="used committed", trap="halted trap")


def extract(path, regs):
    s = path.read_text().split('slack (')[0]
    cells = [l.split() for l in s.splitlines()
             if re.match(r'^\s+\d+\s+[-.\d]+\s+[-.\d]+\s+[-.\d]+\s+[-.\d]+\s+[v^]', l)]
    ends = [regs[k] for k in re.findall(r'(?:Startpoint|Endpoint): (\S+)', s)]
    setup = -float(re.findall(r'([-.\d]+)\s+[-.\d]+\s+library setup time', s)[0])
    cq = float(cells[0][3])
    comb = sum(float(c[3]) for c in cells[1:])
    bufs = [c for c in cells if c[7].startswith(('(BUF', '(HB'))]
    worst = max(cells[1:], key=lambda c: float(c[3]))
    period = 1000 - float(s.split()[-1])
    if abs(cq + comb + setup - period) > .01:
        raise ValueError(f'Unexplained path delay in {path}')
    return [*ends, len(cells)-1, max(int(c[0]) for c in cells), len(bufs),
            f'{sum(float(c[3]) for c in bufs):.4f}', worst[7].split('_')[0][1:], worst[3],
            worst[0], cells[0][3], f'{comb:.4f}', f'{setup:.4f}', f'{period:.4f}',
            f'{period-666.667:.4f}']


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('mapped', type=Path)
    parser.add_argument('out', type=Path, help='new directory for stage reports')
    args = parser.parse_args()
    design = args.mapped.resolve()
    regs = json.loads((design/'registers.json').read_text())
    smt = (design/'top').read_text().strip() == 'RiscvSimul'

    def family(q):
        if smt:
            if '.' not in q:
                return 'arbitration'
            # Strip exactly the hart or shared lane prefix, retaining
            # queues_N_ext.Memory versus completion_N_ext.Memory.
            q = q.split('.', 1)[1]
        return re.split(r'[_\[]', q)[0]

    groups = WINDOW if 'head' in {family(q) for q in regs.values()} else SCALAR
    targets = {q: g for g, names in groups.items() for q in names.split()}
    families = {}
    for cell, q in regs.items():
        key = family(q)
        # Keep the D7 local multiplier's actual pipeline cuts distinct.
        # Each cell remains in exactly one family. The timing deck is unchanged.
        lane = re.match(r"value_data_unit(?:_\d+)?\.(first|middle|last|high|chunks|carry)", q)
        if lane:
            key = "products-" + lane.group(1)
        families.setdefault(targets.get(key, key), []).append(cell)
    out = args.out
    out.mkdir(exist_ok=False, parents=True)
    for group, cells in families.items():
        (out/f'{group}.cells').write_text(' '.join(cells))
    with (out/'sta.log').open('w') as log:
        subprocess.run(['sta', '-threads', '2', '-no_init', '-exit', Path(__file__).resolve().with_suffix('.tcl')],
                       env=dict(os.environ, design=str(design)), cwd=out, stdout=log,
                       stderr=subprocess.STDOUT, check=True)
    if 'Budgets complete' not in (out/'sta.log').read_text() or (
            (out/'r2r.rpt').read_bytes() != (design/'r2r.rpt').read_bytes()):
        raise ValueError('Incomplete coverage or changed R2R')
    with (out/'budget.csv').open('w') as f:
        rows = csv.writer(f, lineterminator='\n')
        rows.writerow(('group registers launch capture levels max_fanout buffers buffer_ps '
                       'slow_cell slow_ps slow_fanout cq_ps comb_ps setup_ps period_ps excess_ps').split())
        for g, cells in sorted(families.items()):
            rows.writerow([g, len(cells), *extract(out/f'{g}.rpt', regs)])


if __name__ == '__main__':
    main()
