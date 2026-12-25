#!/usr/bin/env python3
"""Bounded message-passing, store-buffering, AMO and LR/SC outcome checks."""
from argparse import ArgumentParser
from pathlib import Path
from regression import FIX, PROJECT, run

p = ArgumentParser()
p.add_argument('--sim', type=Path, default=PROJECT/'build/hart/VSummitHart')
p.add_argument('--out', type=Path, default=PROJECT/'build/smp')
opt = p.parse_args()
opt.out.mkdir(exist_ok=True, parents=True)
for index, name in enumerate(['mp', 'sb', 'release', 'reservation'], start=1):
    elf = opt.out / (name+'.elf')
    run('clang','--target=riscv64-unknown-elf','-march=rv64gc','-mabi=lp64d',
        '-nostdlib','-fuse-ld=lld',f'-Wl,-T,{FIX / "link.ld"}',f'-DTEST={index}',
        FIX/'smp/order.S','-o',elf)
    run('spike','-p2','-m256','--isa=rv64gc','--priv=msu',elf)
    for wait in [0, 1, 5, 11]:
        print(name, wait, flush=True)
        run(opt.sim, '--elf',elf,'--harts','2','--wait',str(wait),'--cycles','100000')
