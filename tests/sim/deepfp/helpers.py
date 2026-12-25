"""Count instructions retired in linked functions. Do not charge callees to callers."""
from collections import Counter, defaultdict
import csv
import hashlib
import json
from pathlib import Path
import re
import sys

from elftools.elf.elffile import ELFFile


def group(symbol):
    if re.fullmatch(r'__(?:hidden___)?u?(?:div|mod)[sd]i3', symbol):
        return 'idiv'
    if re.fullmatch(r'__mul[sd]i3', symbol):
        return 'imul'
    if symbol.startswith('__clz'):
        return 'clz'
    if symbol.startswith('__') and symbol[-1].isdigit():
        if 'tf' in symbol:
            return 'tf'
        if 'df' in symbol and 'sf' in symbol:
            return 'sf_df'
        for fmt in ('sf', 'df'):
            if fmt in symbol:
                return fmt
    if symbol in ('cos', 'acos', 'atan', 'pow', 'sqrt', 'fabs', 'floor', 'sin', 'cbrt', 'ceil',
                  'log', 'exp', 'scalbn', 'round', 'fmod', 'copysign') or symbol.startswith(
                      ('__kernel_', '__math_', '__rem_', '__isnan')):
        return 'libm'
    return 'other'


def classify(folder):
    with (folder / 'code.elf').open('rb') as f:
        elf = ELFFile(f)
        funcs = defaultdict(list)
        for symbol in elf.get_section_by_name('.symtab').iter_symbols():
            if symbol['st_info']['type'] == 'STT_FUNC' and symbol['st_size']:
                funcs[symbol['st_value'], symbol['st_size']].append(symbol.name)
    hits = Counter()
    counts = dict(tuple(map(int, line.split())) for line in
                  (folder / 'frequencies').read_text().splitlines())
    total = sum(counts.values())
    # Smallest containing range first for nested entry points, coalesce aliases.
    for (addr, size), names in sorted(funcs.items(), key=lambda kv: kv[0][1]):
        n = sum(counts.pop(pc, 0) for pc in range(addr, addr + size, 4))
        if n:
            hits['|'.join(sorted(names, key=lambda name: (len(name), name)))] += n
    hits['(unattributed)'] = sum(counts.values())
    cat = Counter()
    for name, count in hits.items():
        cat[group(name.split('|')[0])] += count
    assert total == sum(cat.values())
    return total, cat, hits


def report(root, out):
    out.mkdir(exist_ok=True, parents=True)
    by_name = {}
    with (out / 'helpers.csv').open('w') as f:
        fields = 'build program isa retired sf df sf_df tf imul idiv clz libm other image_sha256'.split()
        writer = csv.DictWriter(f, fieldnames=fields, lineterminator="\n")
        writer.writeheader()
        for path in sorted(root.glob('o[13]/*/*/frequencies')):
            d = path.parent
            v = json.loads((d / 'verified.json').read_text())
            total, cat, hits = classify(d)
            assert total == v['retired'], (d, total, v['retired'])
            assert hashlib.sha256((d/'code.bin').read_bytes()).hexdigest() == v['sha256']
            by_name[str(d.relative_to(root))] = hits
            writer.writerow(dict(build=v['opt'], program=v['name'], isa=v['isa'], retired=total,
                                 image_sha256=v['sha256'], **{k:cat[k] for k in fields[4:-1]}))
    (out / 'symbols.json').write_text(json.dumps(by_name, sort_keys=True, indent=2) + '\n')


if __name__ == '__main__':
    report(*map(Path, sys.argv[1:]))
