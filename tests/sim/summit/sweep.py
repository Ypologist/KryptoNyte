#!/usr/bin/env python3
"""Run nested ACT3 trees, preserving distinct source paths and both wait cases."""
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path
from argparse import ArgumentParser
from hashlib import sha256
import csv
from subprocess import run, TimeoutExpired

p = ArgumentParser()
p.add_argument('sim', type=Path)
p.add_argument('src', type=Path)
p.add_argument('out', type=Path)
p.add_argument('-j', type=int, default=3)
p.add_argument('--limit', type=int, default=2000000)
p.add_argument('--timeout', type=int, default=90, help='per-case wall time in seconds, independent of the cycle limit')
p.add_argument('--resume', action='store_true')
opt = p.parse_args()


binary = sha256(opt.sim.read_bytes()).digest()
manifest = opt.src / 'summary.tsv'
if manifest.is_file():
    with manifest.open() as fd:
        records = list(csv.DictReader(fd, delimiter='\t'))
    if not records or any(row['status'] != 'PASS' for row in records):
        raise SystemExit('missing or failed reference runs')


def gate(arg):
    path, delay = arg
    result = opt.out / path
    log = result / f'wait{delay}.log'
    out = result / f'wait{delay}.sig'
    ref = opt.src / path / 'test.signature'
    ok = result / f'wait{delay}.ok'
    result.mkdir(exist_ok=True, parents=True)
    elf = ref.with_name('test.elf')
    fingerprint = sha256(binary + elf.read_bytes() + ref.read_bytes() +
                         f'{delay}:{opt.limit}'.encode()).hexdigest()
    if (opt.resume and ok.is_file() and ok.read_text() == fingerprint
            and out.is_file() and out.read_bytes() == ref.read_bytes()):
        return path, delay, 'PASS'
    ok.unlink(missing_ok=True)
    out.unlink(missing_ok=True)
    try:
        with log.open('w') as fd:
            rc = run([opt.sim, '--elf', elf,
                      '--cycles', str(opt.limit), '--wait', str(delay), '--signature', out],
                     timeout=opt.timeout, stdout=fd, stderr=fd)
        if rc.returncode:
            return path, delay, 'SIM'
        if out.read_bytes() != ref.read_bytes():
            return path, delay, 'MISMATCH'
    except TimeoutExpired:
        return path, delay, 'TIMEOUT'
    ok.write_text(fingerprint)
    return path, delay, 'PASS'


tests = [(f.parent.relative_to(opt.src), w)
         for f in sorted(opt.src.rglob('test.signature')) if f.stat().st_size for w in (0, 5)]
if manifest.is_file() and len(tests) != 2*len(records):
    raise SystemExit('incomplete or mixed signature tree')
if not tests:
    raise SystemExit('No reference signatures')
opt.out.mkdir(parents=True, exist_ok=True)
with ThreadPoolExecutor(opt.j) as pool, (opt.out / 'summary.tsv').open('w') as report:
    count = 0
    for name, wait, status in pool.map(gate, tests):
        print(name, wait, status, sep='\t', file=report, flush=True)
        if status == 'PASS':
            count += 1
        else:
            print(name, wait, status, flush=True)
print(f'{count}/{len(tests)} matched')
raise SystemExit(int(count != len(tests)))
