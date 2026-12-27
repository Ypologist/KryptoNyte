#!/usr/bin/env python3
"""Replay the three Horizon policies on matching cold guests."""
from argparse import ArgumentParser
from hashlib import sha256
from pathlib import Path
import csv
import os
import re
import subprocess

from basin import KEYS, WIDE, check_meter, check
from horizon import measure

GUESTS = {
    'coremark': ('f5c06e6dbac570f70964c4671e32a4c5aad59fdca82ede869a1111f4294f0f6f',405020),
    'fir': ('d5986bf4cf5daff2c55744e29872bf2af0cb9dfc528d387e50293a849a153a59',36696),
}


def guest(cli,key,mode):
    elf,ref = [cli.work/key/k for k in ('code.elf','ref')]
    sha,n = GUESTS[key]
    check(sha256(elf.read_bytes()).hexdigest()==sha and ref.is_file(),key)
    flags = dict(AHEAD=mode,GROVE=1,FOLD=3,WEAVE=1,RELAY=0,LATE=1,TIDE=0,BROOK=0)
    flags.update(zip(KEYS,WIDE))
    settings = {'SUMMIT_'+k:str(v) for k,v in flags.items()}
    draft = [str(cli.sim)]+[f'{k}={v}' for k,v in sorted(settings.items())]
    dst = cli.out/f'{key}-{mode}'
    if not cli.check:
        dst.mkdir(parents=True)
        (dst/'config').write_text('\n'.join(draft)+'\n')
        env = {k:v for k,v in os.environ.items() if not k.startswith(('SUMMIT_','TERRACE_'))}
        with (dst/'rtl.log').open('x') as log:
            subprocess.run([cli.sim,'--elf',elf,'--spike',ref,'--cycles','5000000'],
                           stdout=log,stderr=log,env={**env,**settings},check=True)
    else:
        check((dst/'pass.rc').read_text().strip()=='0',dst)
    check((dst/'config').read_text().splitlines()==draft,dst)
    text = (dst/'rtl.log').read_text()
    summary, = re.findall(r'^shared mode=terrace check=0 .*$',text,re.M)
    check(re.findall(r'^matched=(\d+)$',text,re.M)==[str(n)],dst)
    check(f'retired={n},0 ' in summary and 'traps=0,0 exit=1 visible=1' in summary,dst)
    clocks = int(re.search(r'cycles=(\d+)',summary)[1])
    check_meter(text,WIDE,clocks,1)
    counts = measure(text,0,mode)
    full,empty = map(int,re.search(r'^window h=0 full=(\d+) empty=(\d+) ',text,re.M).groups())
    check(0<=full<=clocks and 0<=empty<=clocks,dst)
    if not cli.check:
        (dst/'pass.rc').write_text('0\n')
    row = dict(guest=key,elf=sha,retired=n,mode=mode,clocks=clocks,windowFull=full,
               noSupply=empty,**counts)
    return row,[line for line in text.splitlines() if not line.startswith('ahead ')]


if __name__=='__main__':
    parser = ArgumentParser(description=__doc__)
    parser.add_argument('sim',type=Path)
    parser.add_argument('work',type=Path)
    parser.add_argument('out',type=Path)
    parser.add_argument('--check',action='store_true')
    args = parser.parse_args()
    rows = []
    for name in GUESTS:
        for mode in range(3):
            row,events = guest(args,name,mode)
            if mode==0:
                live = events
            rows.append(dict(row,sameCounters=int(events==live)))
    with (args.out/'routes.csv').open('w',newline='') as f:
        writer = csv.DictWriter(f,rows[0].keys(),lineterminator='\n')
        writer.writeheader()
        writer.writerows(rows)
    print('Checked six cold guests and reconstructed route accounting.')
