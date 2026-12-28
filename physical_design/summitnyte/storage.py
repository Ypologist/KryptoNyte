"""Count logical storage and address expressions in an unflattened SummitNyte design."""
from collections import Counter
from pathlib import Path
import csv
import json
import re
import sys

COLUMNS = ('module instance array copies bits reads fixedReads readExpressions '
           'writes fixedWrites writeExpressions').split()


def require(condition, reason):
    if not condition:
        raise ValueError(reason)


def hierarchy(report):
    """Expand instance counts, including modules used through several parents."""
    modules = {name.lstrip('\\'): m for name, m in report['modules'].items()}
    copies = Counter()

    def visit(name, ancestors, n):
        require(name not in ancestors, 'recursive module')
        copies[name] += n
        for child, count in modules[name]['num_cells_by_type'].items():
            child = child.lstrip('\\')
            if child in modules:
                visit(child, ancestors | {name}, count * n)
            else:
                require(child.startswith('$'), 'unresolved cell ' + child)

    visit('Confluence', set(), 1)
    for attr in ('num_memories', 'num_memory_bits'):
        total = sum(n * modules[k][attr] for k, n in copies.items())
        require(total == report['design'][attr], 'hierarchy disagrees with stat on ' + attr)
    return modules, copies


def addresses(lines):
    """Visit only the connections selected by storage.sh, never the RTL text."""
    parent = None
    kind = None
    for line in lines:
        line = line.strip()
        if line.startswith('module '):
            parent = line.split()[1].lstrip('\\')
        elif line.startswith('cell '):
            require(parent and kind is None, 'missing parent or unexpected cell')
            _, kind, name = [x.lstrip('\\') for x in line.split()]
            ports = {}
        elif line == 'end' and kind:
            yield parent, kind, name, ports
            kind = None
        elif kind and line.startswith('connect '):
            _, pin, expr = line.split(maxsplit=2)
            m = re.fullmatch(r'\\([RW]\d+)_addr', pin)
            if m:
                key = m[1]
                require(key not in ports, 'duplicate address pin')
                ports[key] = expr
    require(kind is None, 'incomplete cell')


def describe(ports, side, size, count):
    names = {k for k in ports if k.startswith(side)}
    require(names == {side + str(i) for i in range(count)}, 'missing or unexpected address')
    # Signal names are compared within this instance only. A distinct spelling
    # need not select a distinct value, and enable signals may differ.
    expressions = Counter(ports[k] for k in names)
    fixed = 0
    for expr, n in expressions.items():
        if re.fullmatch(r"\d+'[01]+", expr):
            require(int(expr.split("'")[1], 2) < size, 'out-of-bounds fixed index')
            fixed += n
        else:
            require(expr.startswith(('\\', '$', '{')), 'unrecognized RTLIL address ' + expr)
    variable = {ports[k] for k in names if ports[k].startswith(('\\', '$', '{'))}
    return [count, fixed, len(variable)]


def analyze(report, lines):
    modules, copies = hierarchy(report)
    rows = []
    parents = Counter()
    expected = Counter()
    for parent in copies:
        for child, count in modules[parent]['num_cells_by_type'].items():
            if re.fullmatch(r'\w+_\d+x\d+', child):
                expected[parent, child] += count
    for parent, kind, inst, ports in addresses(lines):
        require((parent, kind) in expected, 'unknown array ' + kind)
        parents[parent, kind] += 1
        mod = modules[kind]
        words, width = map(int, kind.rsplit('_', 1)[1].split('x'))
        require(mod['num_memories'] == 1 and mod['num_memory_bits'] == words * width,
                'inconsistent wrapper ' + kind)
        kinds = mod['num_cells_by_type']
        rd = kinds.get('$memrd', 0) + kinds.get('$memrd_v2', 0)
        wr = kinds.get('$memwr', 0) + kinds.get('$memwr_v2', 0)
        reads = describe(ports, 'R', words, rd)
        writes = describe(ports, 'W', words, wr)
        rows.append([parent, inst, kind, copies[parent], words * width, *reads, *writes])
    require(parents == expected and rows, 'instance count')
    require(len({tuple(r[:2]) for r in rows}) == len(rows), 'duplicate instance')
    # An inferred ROM inside a logic module has no external memory address pins.
    # Keep such storage visible in the totals without inventing port counts.
    wrapped = {r[2] for r in rows}
    internal = {k: (copies[k], modules[k]['num_memories'], modules[k]['num_memory_bits'])
                for k in copies if k not in wrapped and modules[k]['num_memories']}
    memories = sum(r[3] for r in rows) + sum(n * m for n, m, _ in internal.values())
    bits = sum(r[3] * r[4] for r in rows) + sum(n * b for n, _, b in internal.values())
    require((memories, bits) == (report['design']['num_memories'],
                                  report['design']['num_memory_bits']), 'memory coverage')
    return sorted(rows), internal


def main(folder):
    report = json.loads((folder / 'design.json').read_text())
    with (folder / 'connections.il').open() as f:
        rows, inside = analyze(report, f)
    with (folder / 'storage.csv').open('w', newline='') as f:
        writer = csv.writer(f, lineterminator='\n')
        writer.writerow(COLUMNS)
        writer.writerows(rows)
    for name, (n, m, bits) in sorted(inside.items()):
        print(f'{name} internal, {n} copies of {m} memories totaling {bits} bits per copy')
    d = report['design']
    print(f"Core total {d['num_memories']} memories and {d['num_memory_bits']} bits")


if __name__ == '__main__':
    main(Path(sys.argv[1]))
