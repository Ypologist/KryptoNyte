#!/usr/bin/env python3
"""Require precise denied accesses and actual wide translated execution."""
from argparse import ArgumentParser
import os
import re
import subprocess as sp
from pathlib import Path

from regression import PROJECT, compare, run

FIXTURE = PROJECT / 'src/test/resources'
SIM = Path(__file__).resolve().parent


def require(ok, item):
    if not ok:
        raise ValueError(item)


def build(out, name):
    obj = out / (name+'.o')
    elf = out / (name+'.elf')
    ref = elf.with_suffix('.spike')
    run('clang', '--target=riscv64-unknown-elf', '-march=rv64gc', '-mabi=lp64d',
        '-c', FIXTURE/(name+'.S'), '-o', obj)
    run('ld.lld', '-T', SIM/'workloads/link.ld', obj, '-o', elf)
    sp.run(['spike', '-m256', '--isa=rv64gc', '--priv=msu', '--log-commits',
            f'--log={ref}', elf], timeout=8, check=True)
    return elf, ref


def exercise(args, name, traps):
    elf, ref = build(args.out, name)
    if args.spike_only:
        print(name, 'reference passed')
        return
    for wait in (0,5):
        for service in ('direct', 'terrace'):
            label = f'{name}-{service}-{wait}'
            trace = args.out/(label+'.trace')
            log = args.out/(label+'.log')
            extras = ['--direct'] if service=='direct' else []
            env = dict(os.environ, SUMMIT_RELAY='3', SUMMIT_FOLD='3', SUMMIT_GROVE='2',
                       SUMMIT_WEAVE='1', SUMMIT_TIDE='1',
                       SUMMIT_BROOK='0' if extras else '3')
            env.pop('SUMMIT_DIRECT', None)
            with log.open('w') as f:
                sp.run([args.sim,'--elf',elf,'--cycles','200000','--wait',str(wait),
                        '--trace',trace,*extras], check=True, env=env, timeout=360,
                       stdout=f, stderr=f)
            n = compare(ref,trace)
            text = log.read_text()
            require('exit=1 visible=1' in text and f'shared mode={service} ' in text, label)
            causes = re.findall(r'^trap h0 .*?cause=(\w+) ',text,flags=re.M)
            require(causes==traps,(label,causes))
            row = next(r for r in text.splitlines() if r.startswith('atlas h=0 '))
            data = {k:int(v) for k,v in re.findall(r'(\w+)=(\d+)',row)}
            if name=='atlas-alias':
                require(data['u']>2048 and data['peakU']>1 and min(data['reads'],data['writes'])>0,row)
                require(re.search(r'^trap h0 .*?cause=f tval=100000001018$',text,re.M),label)
                # Count all valid retirements including the scalar fallback.
                # At least one real multi-instruction U group must be visible.
                edges = {}
                for line in trace.read_text().splitlines():
                    cycle,_,priv,*_ = line.split()
                    if priv=='0':
                        edges[cycle] = edges.get(cycle,0)+1
                require(max(edges.values())==data['peakU'],row)
            if name=='atlas-pmp':
                # The surrounding instructions may issue wide. No byte of the
                # partially protected data page can use a translated fast port.
                require(data['s']>0 and data['reads']==data['writes']==0,row)
            print(label,n,'matched',row,flush=True)


def main():
    parser = ArgumentParser()
    parser.add_argument('sim',type=Path)
    parser.add_argument('out',type=Path)
    parser.add_argument('--spike-only',action='store_true')
    args = parser.parse_args()
    args.out.mkdir(exist_ok=True,parents=True)
    exercise(args,'sv48',['d','d'])
    exercise(args,'atlas-pmp',['5'])
    exercise(args,'atlas-alias',['f'])


if __name__=='__main__':
    main()
