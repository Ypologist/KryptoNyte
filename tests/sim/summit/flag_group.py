#!/usr/bin/env python3
"""Check per-operation flags and sticky updates across a six-FMA edge."""
from argparse import ArgumentParser
from pathlib import Path
import re
import subprocess as sp

from regression import FIX, compare, run


def check_trace(trace, symbols):
    rows = [line.split() for line in trace.read_text().splitlines()]
    # [cycle hart mode pc bits destination data flags]
    groups = [('double_group', [5, 3, 16, 16, 0, 1], 31),
              ('single_group', [0, 1, 16, 16, 3, 5], 23)]
    edges = []
    for label, flags, combined in groups:
        pc = symbols[label]
        packet = [r for r in rows if pc <= int(r[3], 16) < pc+32]
        assert [int(r[3], 16) for r in packet] == list(range(pc, pc+32, 4)), trace
        assert [r[5] for r in packet[:6]] == [f'f{i}' for i in range(16, 22)], trace
        assert [int(r[7], 16) for r in packet[:6]] == flags, (trace, packet)
        assert len({r[0] for r in packet}) == 1, (trace, packet)
        csr, = [r for r in rows if int(r[3], 16) == pc+32]
        assert int(csr[6], 16) == combined and int(csr[0]) > int(packet[0][0]), trace
        edges.append(int(packet[0][0]))
    return edges


def main():
    p = ArgumentParser()
    p.add_argument('out', type=Path)
    p.add_argument('sims', nargs='+', type=Path, help='single-hart six-pipe RV64GC simulators')
    args = p.parse_args()
    args.out.mkdir(parents=True, exist_ok=True)
    elf = args.out/'flags.elf'
    ref = elf.with_suffix('.ref')
    run('clang', '--target=riscv64-unknown-elf', '-march=rv64gc', '-mabi=lp64d',
        '-nostdlib', '-fuse-ld=lld', f'-Wl,-T,{FIX/"link.ld"}', FIX/'flag-group.S', '-o', elf)
    run('spike', '--isa=rv64gc', '--priv=msu', '-m256', '--log-commits', f'--log={ref}', elf)
    names = sp.check_output(['riscv64-unknown-elf-nm', elf], text=True)
    symbols = {fields[2]:int(fields[0], 16) for line in names.splitlines()
               if len(fields := line.split()) == 3}
    for i, sim in enumerate(args.sims):
        for wait in (0, 1, 5, 11):
            dst = args.out/f'{i}-{wait}'
            trace = dst.with_suffix('.trace')
            with dst.with_suffix('.log').open('w') as log:
                sp.run([sim, '--elf', elf, '--trace', trace, '--spike', ref, '--wait', str(wait),
                        '--cycles', '200000'], stderr=log, timeout=60, check=True)
            stats = dict(re.findall(r'(\w+)=(\d+)', dst.with_suffix('.log').read_text()))
            assert stats['traps'] == '0' and stats['exit'] == '1'
            assert int(stats['matched']) == int(stats['retired']) == compare(ref, trace)
            edges = check_trace(trace, symbols)
            print(sim, wait, stats['retired'], stats['cycles'], *edges)


if __name__ == '__main__':
    main()
