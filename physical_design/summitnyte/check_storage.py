"""Check both published inventories against the Yosys reports in the lab."""
import csv
import json
from pathlib import Path
import sys

from storage import COLUMNS, analyze, require

EXPECTED = {
    'confluence': [40, 1170688, 1170688, 624, 256, 366, 274, 0, 274],
    'cairn10': [105, 2105024, 1973952, 1764, 320, 1342, 622, 0, 602],
}
WINDOW = {
    'savedAddress_ext': [10240, 180, 160, 10, 10, 0, 10],
    'maps_ext': [122880, 1, 0, 1, 10, 0, 10],
    'stacks_ext': [83200, 2, 0, 1, 10, 0, 10],
    'value_ext': [16384, 86, 0, 66, 50, 0, 40],
    'upper_ext': [16384, 46, 0, 46, 6, 0, 6],
}


def compare(reader, rows):
    require(next(reader, None) == COLUMNS, 'storage column names')
    require(list(reader) == [list(map(str, r)) for r in rows], 'stale storage rows')


def check(root):
    for preset, expected in EXPECTED.items():
        folder = root / preset
        report = json.loads((folder / 'design.json').read_text())
        require(report['creator'].startswith('Yosys 0.52 '), 'tool version')
        with (folder / 'connections.il').open() as f:
            rows, inside = analyze(report, f)
        with (folder / 'storage.csv').open() as f:
            compare(csv.reader(f), rows)
        d = report['design']
        total = [d['num_memories'], d['num_memory_bits']]
        total += [sum(r[3] * r[i] for r in rows) for i in range(4, 11)]
        require(total == expected, 'storage budget for ' + preset)
        window = {r[1]: r for r in rows if r[0] == 'PackedWindow'}
        if preset == 'cairn10':
            require(inside == {'CoveRound': (2, 16, 65536)}, 'internal arrays')
            for k, values in WINDOW.items():
                require(window[k][3:] == [2, *values], 'address connections for ' + k)
        else:
            require(not inside and window['savedAddress_ext'][5:8] == [136, 128, 8],
                    'eight-wide control')
        print(preset, *total)


if __name__ == '__main__':
    check(Path(sys.argv[1]))
