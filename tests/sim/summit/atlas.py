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
    flags=[]
    source=name
    if name in ('atlas-tor','atlas-revoke'):
        source='atlas-pmp'
        flags.append('-DATLAS_TOR')
    if name=='atlas-revoke':
        flags.append('-DATLAS_REVOKE')
    run('clang', '--target=riscv64-unknown-elf', '-march=rv64gc', '-mabi=lp64d',
        '-c', *flags, FIXTURE/(source+'.S'), '-o', obj)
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
            if name=='atlas-remap':
                require(n==1024 and data['peakS']>1 and data['reads']>100 and data['writes']>100,row)
                require(re.search(r'^trap h0 .*?cause=f tval=40000008$',text,re.M),label)
                # The ELF and the hart agree on the faulting instruction.
                symbols=sp.check_output(['riscv64-unknown-elf-nm',elf],text=True)
                pc=int(re.search(r'^(\w+) T fail_store$',symbols,re.M)[1],16)
                require(f'pc={pc:x} cause=f tval=40000008' in text,label)
            if name=='atlas-revoke':
                require(data['reads']>0 and data['peakS']>1,row)
            if name in ('atlas-pmp','atlas-tor'):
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
    exercise(args,'atlas-remap',['f'])
    exercise(args,'atlas-tor',['5'])
    exercise(args,'atlas-revoke',['9','5'])


if __name__=='__main__':
    main()
