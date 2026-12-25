"""Recover original register names across dfflibmap's QN inversions and ABC."""
from collections import Counter
import json
from pathlib import Path
import re


def instances(path):
    # Both files are emitted from the same design, in the same cell order.
    return re.findall(r'^  (\w+_ASAP7_75t_R) (\S+) +\($', path.read_text(), re.M)


def verify_pins(folder):
    # A bijection of wire names at *every* input/output pin is required,
    # so a same-cell permutation in the two Verilog dumps cannot silently
    # pass merely because all physical flops have the same cell type.
    forward, reverse = {}, {}
    pin_count = 0
    port = re.compile(r'    \.(\w+)\((.*)\),?\s*$')
    with (folder / 'netlist.v').open() as plain, (folder / 'names.v').open() as named:
        def pins(stream):
            for line in stream:
                m = port.fullmatch(line)
                if line.lstrip().startswith('.') and not m:
                    raise ValueError(f"Unexpected cell connection {line}")
                if m:
                    yield m[1], m[2].strip()
        for (a, short), (b, original) in zip(pins(plain), pins(named), strict=True):
            if (a != b or forward.setdefault(short, original) != original
                    or reverse.setdefault(original, short) != short):
                raise ValueError(f"Ambiguous pin mapping at {a} {short} / {b} {original}")
            pin_count += 1
    if pin_count == 0:
        raise ValueError("No pin connections")
    return pin_count


def labels(folder):
    connections = verify_pins(folder)
    cells = instances(folder / "netlist.v")
    named = instances(folder / "names.v")
    if not cells or [x[0] for x in cells] != [x[0] for x in named]:
        raise ValueError("Cell sequence changed between named and numbered dumps")
    stats = Counter(t for t, _ in cells)
    inv = {}
    regs = {}
    for kind, name, body in re.findall(r'^  cell (\S+) (\S+)\n(.*?)^  end$', (folder / "dff.il").read_text(), re.M | re.S):
        nets = dict(re.findall(r'connect \\(\w+) ([^\n]+)', body))
        if kind == '$_NOT_':
            if 'dfflibmap' in nets["A"]:
                inv[nets["A"]] = nets["Y"]
        else:
            regs[name] = nets.get('QN', nets.get('Q'))
    result = {}
    for (cell, number), (_, name) in zip(cells, named):
        if cell.startswith('DFF'):
            pin = regs[name.removeprefix('\\')]
            net = inv[pin] if 'dfflibmap' in pin else pin
            result[number] = net.removeprefix('\\').replace(' ', '')
    if not result or len(set(result.values())) != len(result) or len(result) != len(regs):
        raise ValueError("Incomplete register inventory")
    (folder / "registers.json").write_text(json.dumps(result, indent=2) + '\n')
    (folder / "cells.json").write_text(json.dumps(stats, indent=2) + '\n')
    # Endpoint classes are subsets of the register-only check. An issue
    # grant is captured at the input to the register-read stage.
    for group, pattern in {
        'control': r'^(pc|pcReg|fetchPc|pc\.pcReg|head|tail|count|live|fMask|dMask|dispatchMask|lastStore|known)(?:$|_|\[)',
        'rename': r'^(speculative|free|dispatch|reserved|maps|suffix)(?:$|_|\[)',
        'issue': r'^(read|reading|pending)(?:$|_|\[)',
        'writeback': r'^(prf|busy|complete|completion)(?:$|_|\[)',
    }.items():
        names = [cell for cell, net in result.items() if re.match(pattern, net)]
        (folder / (group + ".cells")).write_text(" ".join(names))
    print(folder.name, len(cells), 'cells,', len(result), 'registers,', connections, 'verified pins')


if __name__ == '__main__':
    import sys
    labels(Path(sys.argv[1]))
