"""Build a bounded RV64GC Sail profile from the ACT4 Sail example."""
import json
import csv
import subprocess as sp
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path
from argparse import ArgumentParser
import re

cli=ArgumentParser()
cli.add_argument('act', type=Path)
cli.add_argument('out', type=Path)
cli.add_argument("references",type=Path)
cli.add_argument("--sail",default="sail_riscv_sim")
cli.add_argument("-j",type=int,default=1)
cli.add_argument('--resume',action='store_true',help='Reuse only verified signatures from the same profile')
args=cli.parse_args()
source=args.act/'config/sail/sail-rv64-max/sail.json'
model=json.loads(re.sub(r'(?m)^\s*//.*','',source.read_text()))
assert '0.17.1' in model['$schema']
base=model['base']
for key,value in [('medeleg','0xb3ff'),('mideleg','0x222')]:
    base[key]['delegatable_bits']['value']=value
for level in ('m','s'):
    base[level+'counteren_writable_bits']['value']='0x7'
mem=model['memory']
mem['pmp'].update(count=16,usable_count=16)
for access in ('load_store','amo','lrsc'):
    mem['misaligned']['exceptions'][access]={'Some':'AlignmentException'}
ram=next(r for r in mem['regions'] if r['base']['value']=='0x80000000')
ram['size']['value']='0x10000000'
ram['attributes']['misaligned_atomicity_granule_size_exp']=0
ram['attributes']['vector_misaligned_atomicity_granule_size_exp']=0
enabled=set('M A F D C S U Zicntr Zicsr Zifencei Zmmul Zaamo Zalrsc Zca Zcd Svbare Sv39 Svade Svadu'.split())
ext=model['extensions']
for key,settings in ext.items():
    if 'supported' in settings:
        settings['supported']=key in enabled
    if 'mutable_misa' in settings:
        settings['mutable_misa']=False
ext['V']['support_level']='Disabled'
for key,value in ext["Stateen"].items():
    if "supported" in value:
        value["supported"]=False
    else:
        for name in value:
            value[name]="CSRBit_ReadOnlyZero"
args.out.mkdir(parents=True,exist_ok=True)
profile=args.out/'summit.json'
config=json.dumps(model,indent=2)+'\n'
if args.resume and profile.read_text()!=config:
    raise SystemExit('Sail configuration changed')
profile.write_text(config)

# These are unchanged ACT3 ELFs. ACT4 supplies a starting model configuration
# only. No UDB discovery or architectural-rule coverage is claimed.
if sp.check_output([args.sail, '--version'],text=True).strip()!='0.17.1':
    raise SystemExit('Sail 0.17.1 required')
sp.run([args.sail,'--config',profile,'--validate-config'],check=True)
sp.run([args.sail,'--config',profile,'--print-isa-string'],check=True)
images=sorted(args.references.rglob('test.elf'))
with (args.references/'summary.tsv').open() as f:
    rows=list(csv.DictReader(f,delimiter='\t'))
if not images or len(images)!=len(rows) or not all(r['status']=='PASS' for r in rows):
    raise SystemExit('Incomplete Spike reference tree')


def check(elf):
    rel=elf.parent.relative_to(args.references)
    target=args.out/rel
    target.mkdir(exist_ok=True,parents=True)
    expect=elf.with_suffix('.signature').read_bytes()
    sig=target/'sail.sig'
    log_path=target/'run.log'
    if (args.resume and sig.exists() and expect and sig.read_bytes()==expect and log_path.exists()
            and 'SUCCESS' in log_path.read_text() and sig.stat().st_mtime_ns>elf.stat().st_mtime_ns):
        return rel,'PASS'
    sig.unlink(missing_ok=True)
    with (target/'run.log').open('w') as log:
        try:
            rc=sp.run([args.sail,'--config',profile,'--test-signature',sig,
                       '--signature-granularity','8','--inst-limit','25000000',elf],
                      stdout=log,stderr=sp.STDOUT,timeout=180)
        except sp.TimeoutExpired:
            return rel,'TIMEOUT'
    if rc.returncode or not sig.exists() or 'SUCCESS' not in (target/'run.log').read_text():
        return rel,'RUN'
    return rel,'PASS' if expect and expect==sig.read_bytes() else 'MISMATCH'


passed=0
with ThreadPoolExecutor(args.j) as pool, (args.out/'summary.tsv').open('w') as log:
    print('program','status',sep='\t',file=log)
    for rel,status in pool.map(check,images):
        print(rel,status,sep='\t',file=log,flush=True)
        passed+=status=='PASS'
        if status!='PASS':
            print(rel,status,flush=True)
print(f'{passed}/{len(images)} matched Sail and Spike signatures')
if passed!=len(images):
    raise SystemExit(1)
