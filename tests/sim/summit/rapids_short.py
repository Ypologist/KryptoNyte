#!/usr/bin/env python3
"""Two matched issue-port comparisons on original RV64 whole programs."""
from argparse import ArgumentParser
from hashlib import sha256
from pathlib import Path
import csv
import os
import re
import subprocess
from basin import check, check_meter, WIDE, KEYS

IMAGES = {
    'coremark': ('f5c06e6dbac570f70964c4671e32a4c5aad59fdca82ede869a1111f4294f0f6f',405020),
    'fir': ('d5986bf4cf5daff2c55744e29872bf2af0cb9dfc528d387e50293a849a153a59',36696),
}


def one(args,series,p,kind):
    digest,retired=IMAGES[p]
    elf,ref=[args.programs/p/file for file in ('code.elf','ref')]
    check(sha256(elf.read_bytes()).hexdigest()==digest and ref.is_file(),p)
    exe=getattr(args,kind)
    g,f,w=(2,0,0) if series=='cohort' else (1,3,1)
    cfg=dict(GROVE=g,FOLD=f,WEAVE=w,LATE=1,TIDE=0,BROOK=0,RELAY=0)
    cfg.update(zip(KEYS,WIDE))
    flags={'SUMMIT_'+k:str(v) for k,v in cfg.items()}
    d=args.out/series/(p+'-'+kind)
    target=d/'rtl.log'
    if not args.check:
        env={k:v for k,v in os.environ.items() if not k.startswith(('SUMMIT_','TERRACE_'))}
        d.mkdir(parents=True)
        (d/'config').write_text(str(exe)+'\n'+''.join(f'{k}={v}\n' for k,v in sorted(flags.items())))
        with target.open('x') as log:
            subprocess.run([exe,'--elf',elf,'--spike',ref,'--cycles','5000000'],env={**env,**flags},
                           check=True,stdout=log,stderr=log)
    elif (d/'pass.rc').read_text().strip()!='0':
        raise ValueError(d)
    sim,*opts=(d/'config').read_text().splitlines()
    check(Path(sim)==exe and opts==[f'{k}={v}' for k,v in sorted(flags.items())],d)
    text=target.read_text()
    summary, = re.findall('^shared mode=terrace check=0 .+$',text,re.M)
    check(f'retired={retired},0 ' in summary and 'traps=0,0 exit=1 visible=1' in summary,d)
    check(re.findall(r'^matched=(\d+)$',text,re.M)==[str(retired)],d)
    cycles,issues=re.search(r' cycles=(\d+) retired=\d+,0 issue=(\d+),0 mixed=0 ',summary).groups()
    check_meter(text,WIDE,int(cycles),1)
    for prefix in (f'grove h=0 policy={g} ',f'fold h=0 mode={f} ',f'weave h=0 enabled={w} ',
                   'relay h=0 policy=0 ','tide h=0 enabled=0 '):
        check(prefix in text,(d,prefix))
    if not args.check:
        (d/'pass.rc').write_text('0\n')
    return dict(program=p,elf=digest,retired=retired,grove=g,fold=f,weave=w,
                ports=2 if kind=='two' else 4,cycles=cycles,grants=issues)


if __name__=='__main__':
    cli=ArgumentParser()
    for k in ('two','four','programs','out'):
        cli.add_argument(k,type=Path)
    cli.add_argument('--check',action='store_true')
    args=cli.parse_args()
    check(args.two!=args.four,'need both simulators')
    rows=[one(args,s,p,k) for s in ('cohort','cumulative') for p in IMAGES for k in ('two','four')]
    with (args.out/'short.csv').open('w',newline='') as f:
        w=csv.DictWriter(f,rows[0].keys(),lineterminator='\n')
        w.writeheader()
        w.writerows(rows)
    print('Checked 8 whole programs')
