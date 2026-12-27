#!/usr/bin/env python3
"""Directed RV64 shift-pair weave probe against Spike retirement streams."""
from argparse import ArgumentParser
from pathlib import Path
import os
import re
import subprocess as sp

from confluence import build, golden, intervals, program



def check(ok, why):
    if not ok:
        raise RuntimeError(why)


def cases():
    # The left shift moves the selected low field to the top. The subsequent
    # logical/arithmetic right shift can preserve that field and optionally
    # leave it shifted left by zero through three bits.
    for width, lefts in ((64, (56, 48, 32)), (32, (24, 16))):
        suffix = '' if width == 64 else 'w'
        for left in lefts:
            for delta in range(4):
                right = left - delta
                for op in ('srli', 'srai'):
                    yield (f'{suffix or "d"}_{left}_{op}_{delta}', width, left,
                           op + suffix, right)


def body(positive, dual=False):
    lines = ['.option rvc', 'li t6,0x123456789abcdef0',
             'li s8,0xfedcba9876543210', 'li s11,0x8123456789abcdef',
             'li s7,0', 'c.nop']
    if dual:
        lines += ['bnez a0,peer', 'j owner', 'peer:']
    if positive:
        for index, (_, width, left, rop, right) in enumerate(cases()):
            # Exercise same and different destinations, and multiple negative
            # operands. The two shifts remain adjacent in each candidate.
            source = 's8' if index % 2 else 's11'
            first = 's0' if index % 2 else 's1'
            second = first if index % 3 == 0 else ('s2' if first == 's0' else 's3')
            lines += [f'li t0,{index}', f'li t1,0x8000000000000001',
                      f'{"slliw" if width == 32 else "slli"} {first},{source},{left}',
                      f'{rop} {second},{first},{right}', 'c.nop',
                      f'xor t2,{first},{second}', 'add t6,t6,t2']
        # A branch lands directly on the second instruction, with a valid
        # preinitialized operand. It is intentionally not a candidate pair.
        lines += ['li s4,0x8000000000000001', 'beqz s7,enter_second',
                  'skipped_left: slli s4,s4,56',
                  'enter_second: srli s5,s4,56', 'c.nop']
    else:
        # Near misses: an intervening independent instruction, unequal data
        # flow, and an unsupported first shift amount.
        lines += ['slli s0,s8,56', 'addi s7,s7,1', 'srli s1,s0,56',
                  'slli s2,s8,56', 'srli s3,s11,56',
                  'li s4,128', 'slli s4,s4,57', 'srli s5,s4,56',
                  'li s4,64', 'slli s4,s4,57', 'srai s5,s4,56']
    if dual:
        lines += ['j done', 'owner:']
        # Hart 0 contributes complementary positives; hart 1 above executes
        # its own positives, so both streams exercise pair issue.
        lines += ['.rept 96','slli s6,s8,56', 'srai s6,s6,55', 'add s7,s7,s6', '.endr', 'done:']
    lines += ['.option norvc']
    return '\n'.join(lines)


def expected_log(log, enabled, require_pairs, name, harts):
    rows = re.findall(r'^weave h=(\d+) enabled=(\d+) allocated=(\d+) issued=(\d+) retired=(\d+) ',
                      log, re.M)
    check(sorted(int(row[0]) for row in rows) == list(range(harts)),
          f'{name}: missing or duplicated per-hart weave counters')
    for hart, flag, allocated, issued, retired in rows:
        flag, allocated, issued, retired = map(int, (flag, allocated, issued, retired))
        check(flag == enabled, f'{name}: h{hart} enabled={flag}, expected {enabled}')
        if require_pairs:
            # There are 40 eligible patterns, or 96 for the cooperating
            # owner. Prefix boundaries can leave some pairs separate.
            # The positive programs never squash an issued pair. A timer
            # or a misprediction in a different program may do so.
            candidates = 96 if harts == 2 and hart == '0' else 40
            check(allocated >= issued == retired and 3*candidates//4 <= retired <= candidates,
                  f'{name}: h{hart} pair coverage {allocated}/{issued}/{retired} of {candidates}')
        else:
            check(allocated == issued == retired == 0,
                  f'{name}: h{hart} near miss fused {allocated}/{issued}/{retired}')


def gate(args, name, text, harts, enabled, require_pairs):
    elf = build(args.out, name, program(text, harts))
    ref = elf.with_suffix('.spike')
    sp.run(['spike', f'-p{harts}', '-m256', '--isa=rv64gc', '--priv=msu',
            '--log-commits', f'--log={ref}', elf], check=True, timeout=120)
    expect = intervals(golden(ref), elf, harts)
    for mode,wait,options in (("direct",0,["--direct"]),("cache",5,[])):
        experiment(args,name+"-"+mode,elf,expect,harts,enabled,require_pairs,wait,options)


def experiment(args,name,elf,expect,harts,enabled,require_pairs,wait,options):
    env = dict(os.environ, SUMMIT_WEAVE=str(enabled), SUMMIT_GROVE='2',
               SUMMIT_RELAY='3', SUMMIT_FOLD='3', SUMMIT_REPLAY_LOG='1')
    logpath = elf.with_name(name + '.log')
    for var in ("SUMMIT_DIRECT","TERRACE_GU","SUMMIT_REREAD"):
        env.pop(var, None)
    tracepath = logpath.with_suffix('.trace')
    with logpath.open('w') as fd:
        sp.run([str(args.sim), '--elf', str(elf), '--cycles', '150000',
                '--harts', str(harts), '--trace', str(tracepath), '--wait', str(wait), *options], stdout=fd, stderr=fd, check=True, timeout=180, env=env)
    log = logpath.read_text()
    trace = [line.split() for line in tracepath.read_text().splitlines()]
    actual = intervals(((int(h), int(pc, 16), mode, int(insn, 16), dst,
                         int(value, 16)) for _, h, mode, pc, insn, dst, value, _ in trace),
                       elf, harts)
    check(expect == actual, f'{name}: retirement stream differs from Spike')
    check('exit=1 visible=1' in log, f'{name}: guest did not pass')
    expected_log(log, enabled, require_pairs, name, harts)
    print(name, 'matched', *map(len, actual),
          f'enabled={enabled} fused={int(require_pairs)}', flush=True)


def main():
    p = ArgumentParser(description=__doc__)
    p.add_argument('sim', type=Path)
    p.add_argument('out', type=Path)
    p.add_argument('--case', choices=('all', 'positive', 'near'), default='all')
    args = p.parse_args()
    args.out.mkdir(parents=True, exist_ok=True)
    if args.case in ('all', 'positive'):
        gate(args, 'weave-positive1', body(True), 1, 1, True)
        gate(args, 'weave-positive2', body(True, dual=True), 2, 1, True)
        gate(args, 'weave-disabled', body(True), 1, 0, False)
    if args.case in ('all', 'near'):
        gate(args, 'weave-near', body(False), 1, 1, False)


if __name__ == '__main__':
    main()
