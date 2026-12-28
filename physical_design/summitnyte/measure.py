#!/usr/bin/env python3
"""Collect matched ASAP7 measurements of isolated generated SummitNyte modules."""
from argparse import ArgumentParser
import csv
from hashlib import sha256
import json
from math import isclose
from pathlib import Path
import os
import re
import subprocess
import sys

# Module suffixes are specific to this elaboration, not a stable CIRCT API.
SOURCE = '9b04e20e68f6a779c7a25a6970854375ec159992684c8588b8894009c56cf96f'
BLOCKS = {
    'product': 'RapidsProduct',
    'quotient': 'RapidsDivide',
    'half': 'ArithmeticPipe_2',
    'single': 'ArithmeticPipe',
    'double': 'ArithmeticPipe_1',
    'halfroot': 'FractionPipe_4',
    'singleroot': 'FractionPipe',
    'doubleroot': 'FractionPipe_2',
    'route': 'Horizon',
    'intake': 'SharedDecode',
    'short': 'InletShort',
    'long': 'InletRoots',
}
STAGES = ('launch capture levels max_fanout buffers buffer_ps worst_cell worst_ps '
          'worst_fanout cq_ps logic_ps setup_ps r2r_ps').split()


def require(ok, message):
    if not ok:
        raise ValueError(message)


def digest(path):
    with path.open('rb') as f:
        value = sha256()
        for part in iter(lambda: f.read(1024*1024), b''):
            value.update(part)
        return value.hexdigest()


def constraints(data, top, inputs, outputs):
    """Require the recorded clock, every data boundary and no path cuts."""
    rules = [s for s in data.splitlines() if s and not s.startswith('#')]
    expected = ['current_design ' + top, 'create_clock -name clk -period 1000.0000 [get_ports {clock}]']
    require(rules[:2] == expected, 'clock or design')
    boundary = {}
    for command, count in [
        ('set_input_delay 0.0000 -clock [get_clocks {clk}] -add_delay', inputs),
        ('set_output_delay 0.0000 -clock [get_clocks {clk}] -add_delay', outputs),
        ('set_input_transition 50.0000', inputs),
        ('set_load -pin_load 2.0000', outputs),
    ]:
        prefix = command + ' [get_ports {'
        selected = [s[len(prefix):-2] for s in rules if s.startswith(prefix) and s.endswith('}]')]
        require(0 < count == len(selected) == len(set(selected)), command)
        boundary[command.split()[0]] = set(selected)
    require(len(rules) == 2 + 2*(inputs + outputs), 'unexpected constraint')
    x, y = boundary['set_input_delay'], boundary['set_output_delay']
    require(x == boundary['set_input_transition'] and y == boundary['set_load'] and
            x.isdisjoint(y) and 'clock' not in x | y, 'port coverage')


def mapped(folder, area, report, budget):
    name = folder.name
    top = BLOCKS[name]

    def text(filename):
        return (folder / filename).read_text()

    require(text('top').strip() == top and digest(folder/'rtl.sha256') == SOURCE, 'elaboration')
    require(text('netlist.sha256').split() == [digest(folder/'netlist.v'), 'netlist.v'], 'netlist')
    log, synth = text('sta.log'), text('map.log')
    require('Yosys 0.52 ' in synth and 'OpenSTA 3.1.0 ' in log, 'tools')
    require('Analysis complete' in log and '\n time 1ps\n' in log and '\n capacitance 1fF\n' in log and
            '\nError' not in log and not text('setup.rpt').strip(), 'timing coverage')
    inventory, = re.findall(r'^Inventory (\d+) registers (\d+) data_inputs (\d+) outputs$', log, re.M)
    flops, inputs, outputs = map(int, inventory)
    constraints(text('constraints.sdc'), top, inputs, outputs)
    regs, cells = json.loads(text('registers.json')), json.loads(text('cells.json'))
    require(len(regs) == flops > 0, 'register inventory')
    require(not any(k.startswith(('FAx', 'HAx')) for k in cells), 'output-origin arcs')
    require(all(k in area and n > 0 for k,n in cells.items()), 'cell inventory')
    # Yosys counts hierarchy markers. They are absent from Liberty and the gate netlist.
    header = synth.rsplit('Number of cells:', 1)[1]
    count = int(header.split()[0])
    markers = sum(map(int, re.findall(r'^\s*\$scopeinfo\s+(\d+)\s*$', header, re.M)))
    inventory = {k: int(v) for k, v in
                 re.findall(r'^\s*(\w+_ASAP7_75t_R)\s+(\d+)\s*$', header, re.M)}
    require(inventory == cells and sum(cells.values()) + markers == count, 'cell count')
    size = sum(area[k]*v for k,v in cells.items())
    stat = re.findall(r'Chip area for module .*?:\s+([\d.]+)', synth)[-1]
    require(isclose(size, float(stat), abs_tol=1e-6), 'area')
    paths = {}
    for stem in ['overall','r2r','inputs','outputs','through','hold']:
        paths.update(report.timing(folder, stem, regs))
    require(paths['overall'] == max(paths.get(k, 0) for k in report.CLASSES), 'limiting path')
    slack, = re.findall(r'^worst slack max ([-.\d]+)', log, re.M)
    require(abs(paths['overall'] + float(slack) - 1000) < 0.001, 'maximum slack')
    row = dict(name=name, top=top, cells=sum(cells.values()), flops=flops, um2=f'{size:.6f}',
               electrical=text('violations.rpt').count('(VIOLATED)'), hold_ps=paths['hold'])
    r2r = budget.extract(folder/'r2r.rpt', regs)
    row.update(zip(STAGES, r2r[:-1], strict=True))
    require((row['launch'], row['capture']) == (paths['r2r_from'], paths['r2r_to']) and
            float(row['r2r_ps']) == paths['r2r'], 'register endpoints')
    for stem in ['inputs', 'outputs', 'through', 'overall']:
        row[stem + '_ps'] = paths.get(stem, '')
    row.update(overall_from=paths['overall_from'], overall_to=paths['overall_to'])
    return row


FLOW = 'c9724d0c26d6561620e47fbc41314df40eddd41456350a229adfbca34930e38a'
INPUTS = ('budget.py core.abc core.sdc library.py load.constr map.sh mapped.tcl '
          'registers.py report.py sta.sh').split()


def manifest(folder, files):
    """Same file order and format as LC_ALL=C sha256sum."""
    return sha256(''.join(f'{digest(folder / f)}  {f}\n' for f in files).encode()).hexdigest()


def run(pd, library, output, src, name):
    require(not (output / name).exists(), 'choose a fresh destination for ' + name)
    env = dict(os.environ, LC_ALL='C', ASAP7_LIB=str(library.absolute()),
               ASAP7_OUT=str(output.absolute()))
    # Keep the space-free path to scratch for Yosys, including symlinks.
    for args in [[pd/'map.sh', name, BLOCKS[name], src], [pd/'sta.sh', output/name]]:
        subprocess.run(args, env=env, check=True, stdout=sys.stderr)


def main():
    parser = ArgumentParser(description=__doc__)
    parser.add_argument('pd', type=Path, help='pinned physical_design/asap7 directory')
    parser.add_argument('library', type=Path, help='prepared TT Liberty')
    parser.add_argument('root', type=Path, help='mapping directory')
    parser.add_argument('names', nargs='+', choices=BLOCKS)
    parser.add_argument('--map', dest='generated', type=Path,
                        help='create new maps using the specified Cairn10 RTL directory')
    args = parser.parse_args()
    require(len(args.names) == len(set(args.names)), 'duplicate module')
    pd = args.pd.absolute()
    require(manifest(pd, INPUTS) == FLOW, 'expected matching public flow at 19f9676')
    sys.path.insert(0, str(pd))
    import report
    import budget
    area = report.areas(args.library, None)
    if args.generated is not None:
        src = args.generated.absolute()
        require(manifest(src, sorted(p.name for p in src.glob('*.sv'))) == SOURCE, 'Cairn10 RTL')
        for name in args.names:
            run(pd, args.library, args.root.absolute(), src, name)
    rows = [mapped(args.root / name, area, report, budget) for name in args.names]
    out = csv.DictWriter(sys.stdout, fieldnames=list(rows[0]), lineterminator='\n')
    out.writeheader()
    out.writerows(rows)


if __name__ == '__main__':
    main()
