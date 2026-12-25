#!/usr/bin/env python3
"""Measure simultaneous demand transfers using the exact retired PCs."""
from argparse import ArgumentParser
from collections import Counter
from pathlib import Path
import re
import subprocess as sp
from regression import FIX, run

p = ArgumentParser()
p.add_argument("sim", type=Path)
p.add_argument("out", type=Path)
args = p.parse_args()
args.out.mkdir(parents=True, exist_ok=True)

start = """.option norvc
.option norelax
.section .text.init,"ax"
.globl _start,tohost,fromhost
_start:
    la s0,arena
    li s1,7
    .rept 5
    nop
    .endr
kernel:
"""
stop = """
end:
    li t0,1
    j stop
fail:
    li t0,3
stop:
    la t1,tohost
    sd t0,0(t1)
1:  j 1b
.section .tohost,"aw"
.balign 8
tohost: .dword 0
fromhost: .dword 0
.section .data,"aw"
.balign 64
arena:
    .rept 64
    .dword 7
    .endr
    .zero 131072
"""


def stream(stride, hot=False):
    # For the warm steady state use four load sectors and two disjoint
    # store sectors. The stride-64 control sends all six to one bank.
    loads = ''.join(f'    ld a{i},{i*stride}(s0)\n' for i in range(4))
    stores = ''.join(f'    sd s1,{i*stride}(s0)\n' for i in (4, 5))
    check = ''.join(f'    bne a{i},s1,fail\n' for i in range(4))
    prefix = start
    suffix = ''
    count = 512
    if hot:
        count = 256
        prefix = prefix.replace('    .rept 5','    li s4,3\n    .rept 4')
        suffix = '    addi s4,s4,-1\n    beqz s4,2f\n    j kernel\n2:\n'
    return prefix + f'    .rept {count}\n' + loads + stores + """
    addi s2,s2,1
    addi s3,s3,1
    .endr
""" + suffix + check + stop


def second_level():
    # Seven 16 KiB-separated sectors compete for six L1 ways, but index
    # distinct L2 sets. Visit all seven twice without intervening writes.
    return start + """
    li t0,16384
    li t2,0
    .rept 2
    mv t1,s0
    .rept 7
    ld a0,0(t1)
    add t2,t2,a0
    add t1,t1,t0
    .endr
    .endr
    li t0,14
    bne t2,t0,fail
""" + stop


for name, text in [('cold', stream(8)), ('separate', stream(8, True)), ('same', stream(64)), ('reuse', second_level())]:
    src = args.out / (name + '.S')
    src.write_text(text)
    elf = src.with_suffix('.elf')
    ref = src.with_suffix('.ref')
    run('clang', '--target=riscv64-unknown-elf', '-march=rv64gc', '-mabi=lp64d',
        '-nostdlib', '-fuse-ld=lld', f'-Wl,-T,{FIX / "link.ld"}', src, '-o', elf)
    run('spike', '-m256', '--isa=rv64gc', '--priv=msu', '--log-commits',
        f'--log={ref}', elf)
    for latency in (1, 8):
        trace = args.out / f'{name}-{latency}.trace'
        result = sp.run([args.sim, '--elf', elf, '--harts', '1', '--cycles', '150000',
                         '--latency', str(latency), '--spike', ref, '--trace', trace],
                        check=True, timeout=120, stderr=sp.PIPE, text=True)
        trace.with_suffix('.log').write_text(result.stderr)
        stats = {k: int(v) for k, v in re.findall(r'(\w+)=(\d+)', result.stderr)}
        assert stats['matched'] == stats['retired'] and stats['traps'] == 0
        retired = Counter()
        for line in trace.read_text().splitlines():
            cycle, _, _, pc, word, *_ = line.split()
            op = int(word,16) & 127
            if 0x80000020 <= int(pc,16) < 0x80004020 and op in (3,35):
                retired[int(cycle),op] += 1
        simultaneous = sorted(t for (t, op), n in retired.items()
                              if op == 3 and n == 4 and retired[t,35] == 2)
        streak = best = 0
        for i, t in enumerate(simultaneous):
            streak = streak + 1 if i and t == simultaneous[i-1]+1 else 1
            best = max(streak, best)
        print(name, latency, stats['cycles'], stats['contended'], stats['stalls'],
              stats['fills'], stats['l2'], len(simultaneous), best, flush=True)
        if latency > 1:
            assert stats['stalls'] > 0
        if name == 'separate' and latency == 1:
            assert best >= 128 and stats['stores'] >= 1024
        if name == 'same':
            assert stats['contended'] and not simultaneous
        if name == 'reuse':
            assert stats['l2'] >= 1 and stats['fills'] == 14
