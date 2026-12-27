#!/usr/bin/env python3
"""Reproduce the two short, cold capacity sweeps or check their original RTL logs."""
from argparse import ArgumentParser
import csv
from hashlib import sha256
from itertools import product
import os
from pathlib import Path
import re
import subprocess

from basin import BUDGETS, KEYS, NAMES, check_meter, check

IMAGES = {
    'coremark': ('f5c06e6dbac570f70964c4671e32a4c5aad59fdca82ede869a1111f4294f0f6f',405020),
    'fir': ('d5986bf4cf5daff2c55744e29872bf2af0cb9dfc528d387e50293a849a153a59',36696),
}


def variants():
    yield 'base',None
    for key in ('small','previous','wide'):
        yield key,BUDGETS[key]
    for n,l,s in product((128,160),(64,96),(32,64)):
        budget = (n,n,n,l,s)
        if budget not in (BUDGETS['previous'],BUDGETS['wide']):
            yield f'cap-{n}-{l}-{s}',budget
    for i,b in [(80,160),(128,160),(160,64),(160,32)]:
        yield f'credits-{i}-{b}',(160,i,b,96,64)


def capture(args,program,label,budget):
    data = args.programs/program
    digest,n = IMAGES[program]
    elf,ref = data/'code.elf',data/'ref'
    check(sha256(elf.read_bytes()).hexdigest()==digest and ref.is_file(),data)
    config = dict(GROVE=2,LATE=1,RELAY=0,FOLD=0,TIDE=0,WEAVE=0,BROOK=0)
    if budget:
        config.update(zip(KEYS,budget))
    flags = {'SUMMIT_'+k:str(v) for k,v in config.items()}
    sim = args.basin if budget else args.estuary
    d = args.out/f'{program}-{label}'
    if not args.check:
        d.mkdir(parents=True)
        env = {k:v for k,v in os.environ.items() if not k.startswith(('SUMMIT_','TERRACE_'))}
        (d/'config').write_text(str(sim)+'\n'+''.join(f'{k}={v}\n' for k,v in sorted(flags.items())))
        with (d/'rtl.log').open('x') as f:
            subprocess.run([sim,'--elf',elf,'--spike',ref,'--cycles','5000000'],
                           env={**env,**flags},check=True,stdout=f,stderr=f)
    elif (d/'pass.rc').read_text().strip()!='0':
        raise ValueError(d)
    command,*options = (d/'config').read_text().splitlines()
    check(Path(command)==sim and options==[f'{k}={v}' for k,v in sorted(flags.items())],d)
    text=(d/'rtl.log').read_text()
    line, = re.findall('^shared mode=terrace check=0 .+$',text,re.M)
    check(f'retired={n},0 ' in line and 'traps=0,0 exit=1 visible=1' in line,d)
    check(re.findall(r'^matched=(\d+)$',text,re.M)==[str(n)],d)
    clocks=int(re.search(r'cycles=(\d+)',line)[1])
    check(re.search(r' issue=\d+,0 mixed=0 ',line),d)
    check(len(re.findall(r'^basin h=',text,re.M))==(5 if budget else 0),d)
    metric={}
    if budget:
        check_meter(text,budget,clocks,1)
        for key,cap in zip(NAMES,budget):
            total,full,peak = re.search(
                rf'^basin h=0 resource={key} cap={cap} clocks={clocks} sum=(\d+) full=(\d+) peak=(\d+)$',
                text,re.M).groups()
            for part,val in zip(('sum','full','peak'),(total,full,peak)):
                metric[f'{key}_{part}']=val
    if not args.check:
        (d/'pass.rc').write_text('0\n')
    return dict(program=program,case=label,elf=digest,retired=n,cycles=clocks,
                **dict(zip(NAMES,budget or BUDGETS['previous'])),**metric)


def main():
    parser=ArgumentParser()
    for name in ['estuary','basin','programs','out']:
        parser.add_argument(name,type=Path)
    parser.add_argument('--check',action='store_true',help='read completed raw runs only')
    args=parser.parse_args()
    rows=[capture(args,p,k,b) for p in IMAGES for k,b in variants()]
    with (args.out/'capacity.csv').open('w',newline='') as f:
        w=csv.DictWriter(f,rows[-1].keys(),lineterminator='\n')
        w.writeheader()
        w.writerows(rows)
    print(len(rows),'checked guests')


if __name__=='__main__':
    main()
