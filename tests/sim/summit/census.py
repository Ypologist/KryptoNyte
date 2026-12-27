#!/usr/bin/env python3
"""Check issue classes and accepted memory transfers on the pooled ten-wide machine."""
from argparse import ArgumentParser
from collections import Counter
from pathlib import Path
import csv
import os
import re
import tempfile

from confluence import build, check, execute, golden, intervals, program, run
from reach import BAND, TURNS, bins
from basin import NAMES, WIDE


def memory(stride, loop=False):
    # The first four words are read only. Store to distinct addresses.
    # Each context owns a page. All six accesses address normal RAM.
    group = 8 if loop else 96
    return f"""
    la s0,lines
    slli t0,a0,12
    add s0,s0,t0
    li t4,21
    li t5,22
    {"li s1,12" if loop else ""}
1:
    .rept {group}
    ld t0,0(s0)
    ld t1,{stride}(s0)
    ld t2,{2*stride}(s0)
    ld t3,{3*stride}(s0)
    sd t4,{4*stride}(s0)
    sd t5,{5*stride}(s0)
    .endr
    {"addi s1,s1,-1" if loop else ""}
    {"bnez s1,1b" if loop else ""}
    fence rw,rw
    ld t0,{4*stride}(s0)
    ld t1,{5*stride}(s0)
    bne t0,t4,fail
    bne t1,t5,fail
    """


DATA = """
    .balign 4096
lines:
    .rept 1024
    .dword 0x123456789abcdef
    .endr
"""

BRANCHES = """
    li s0,5
    li s1,4
    .rept 384
    bltu s0,s1,fail
    .endr
"""


def measure(path, log, trace):
    with path.open(newline='') as src:
        rows = [{k:int(v) for k,v in r.items()} for r in csv.DictReader(src)]
    summary, = re.findall(r'^shared mode=.*$',log,re.M)
    check('traps=0,0 exit=1 visible=1' in summary and ' check=0 ' in summary,summary)
    def count(key):
        return int(re.search(r' '+key+r'=(\d+)',summary)[1])
    cycles = count('cycles')
    check([r['cycle'] for r in rows]==list(range(cycles)), 'incomplete edge log')
    retired = Counter(int(t[0]) for t in trace)
    grants = [r['h0']+r['h1'] for r in rows]
    for n,r in zip(grants,rows):
        check(0 <= r['branches'] <= 4 and 0 <= r['complex'] <= 4 and 0 <= r['fp'] <= 6, r)
        check(r['branches']+r['complex']+r['fp'] <= n <= 10,r)
        check(0 <= r['read'] <= r['readOffer'] <= 4 and 0 <= r['write'] <= r['writeOffer'] <= 2,r)
        check(retired[r['cycle']] == r['retired'] <= 10, r)
    check(sum(retired.values())==sum(r['retired'] for r in rows), 'extra retirement')
    for k,v in [('issueTotal',grants),('commitTotal',[r['retired'] for r in rows])]:
        frequencies = Counter(v)
        check(bins(log,k,10,cycles) == [frequencies[i] for i in range(11)], k)
    issue = re.search(r' issue=(\d+),(\d+)',summary)
    check([sum(r[k] for r in rows) for k in ('h0','h1')]==[int(v) for v in issue.groups()],summary)
    reads = sum(r['read'] for r in rows)
    writes = sum(r['write'] for r in rows)
    check(reads+writes == count('requests') and writes == count('stores'),summary)
    both = sum(bool(r['h0'] and r['h1']) for r in rows)
    check(both == count('mixed'), summary)
    active = longest = 0
    for r in rows:
        active = active+1 if r['read']==4 and r['write']==2 else 0
        longest = max(longest,active)
    byte_count,shared,width=map(int,re.search(r'^delivery bytes=(\d+) sharedDecode=(\d+) width=(\d+)',log,re.M).groups())
    buffered=bins(log,'buffered',48,cycles)
    check(width==10 and byte_count%64==0 and byte_count<=128*cycles, 'delivery budget')
    return dict(cycles=cycles,retired=len(trace),grants=sum(grants),mixed=both,
                ten=grants.count(10),branch4=sum(r['branches']==4 for r in rows),
                turns2=bins(log,'predictedTaken',2,cycles)[2],
                reads=reads,writes=writes,
                offer42=sum(r['readOffer']==4 and r['writeOffer']==2 for r in rows),
                read4=sum(r['read']==4 for r in rows),write2=sum(r['write']==2 for r in rows),
                both42=sum(r['read']==4 and r['write']==2 for r in rows),longest42=longest,
                bytes=byte_count,admit16=bins(log,'admitted',16,cycles)[16],
                peak=max(i for i,t in enumerate(buffered) if t),dualDecode=shared,
                decode10=bins(log,'decoded',10,cycles)[10],
                allocate10=bins(log,'allocated',10,cycles)[10],
                retire10=bins(log,'commitTotal',10,cycles)[10],
                issue0=sum(r['h0'] for r in rows),issue1=sum(r['h1'] for r in rows))


def guest(args,name,n,text):
    label = f'{name}-{n}'
    source = program(text,n)+DATA
    if args.check:
        elf = args.out/(label+'.elf')
        # Compare executable bytes. A local label added for the loop
        # variant does not change the unrolled guest.
        with tempfile.TemporaryDirectory() as tmp:
            rebuilt = build(Path(tmp),label,source)
            check(rebuilt.read_bytes()==elf.read_bytes(),label)
    else:
        elf = build(args.out,label,source)
    ref = elf.with_suffix('.spike')
    if not args.check:
        run('spike',f'-p{n}','-m256','--isa=rv64gc','--priv=msu','--log-commits',f'--log={ref}',elf)
    expected = intervals(golden(ref),elf,n)
    for mode,wait,opts in [('direct',0,['--direct']),('cached',0,[]),('delayed',5,[])]:
        trial = f'{label}-{mode}'
        path = args.out/(trial+'.csv')
        if args.check:
            log = path.with_suffix('.log').read_text()
            trace = [r.split() for r in path.with_suffix('.trace').read_text().splitlines()]
        else:
            log,trace = execute(args.sim,elf,trial,n,wait,'--grant-log',str(path),*opts)
        check('mode='+('direct' if opts else 'terrace')+' ' in log,trial)
        observed = intervals(((int(h),int(pc,16),priv,int(ins,16),rd,int(val,16))
                             for _,h,priv,pc,ins,rd,val,_ in trace),elf,n)
        check(expected==observed,trial)
        data = measure(path,log,trace)
        for h in range(n):
            # A branch-only guest need not allocate a load entry.
            # Basin's pressure test additionally requires nonzero usage.
            for key,limit in zip(NAMES,WIDE):
                meter, = re.findall(rf'^basin h={h} resource={key} cap={limit} clocks=(\d+) sum=(\d+) full=(\d+) peak=(\d+)$',log,re.M)
                count,total,full,peak = map(int,meter)
                check(count==data['cycles'] and 0<=peak<=limit and peak<=total<=count*peak and
                      full*limit<=total and (peak==limit)==bool(full), (trial,h,key))
            for tag,option in [('relay','policy=0'),('fold','mode=3'),('grove','policy=1'),
                               ('weave','enabled=1'),('tide','enabled=0'),('ahead','mode=0')]:
                check(f'{tag} h={h} {option} ' in log, (trial,h,tag))
        check('estuary mode=1 ' in log and (mode=='direct' or 'brook policy=0 ' in log),trial)
        check((n==2)==(data['mixed']>0) and (n==2)==(data['issue1']>0),trial)
        check(all(len(part)==len(expected[0]) for part in expected),trial)
        if mode=='direct' and n==1:
            if name=='band':
                check(min(data[k] for k in ('ten','retire10','admit16','decode10','allocate10'))>0,trial)
            if name=='conditional':
                check(data['branch4']>0,trial)
            if name=='turns':
                check(data['turns2']>160,trial)
        if name=='loop' and mode=='cached':
            check(data['longest42']>=2,trial)
        print(trial,data,flush=True)
        yield dict(case=name,harts=n,memory=mode,payload=len(expected[0]),**data)


if __name__=='__main__':
    p=ArgumentParser(description=__doc__)
    p.add_argument('sim',type=Path)
    p.add_argument('out',type=Path)
    cases={'spread':memory(72),'lines':memory(64),'same':memory(8),'loop':memory(72,True),'conditional':BRANCHES,'turns':TURNS,'band':BAND}
    p.add_argument('--check',action='store_true',help='verify the same case selection from existing logs')
    p.add_argument('--case',choices=cases)
    p.add_argument('--harts',type=int,choices=[1,2])
    args=p.parse_args()
    if not args.check:
        args.out.mkdir(parents=True)
    for key in list(os.environ):
        if key.startswith(('SUMMIT_','TERRACE_')):
            del os.environ[key]
    os.environ.update(SUMMIT_GROVE='1',SUMMIT_FOLD='3',SUMMIT_WEAVE='1',SUMMIT_LATE='1')
    results=[r for k,text in cases.items() if not args.case or args.case==k
             for n in (1,2) if not args.harts or args.harts==n for r in guest(args,k,n,text)]
    if args.check:
        with (args.out/'totals.csv').open(newline='') as out:
            expected=list(csv.DictReader(out))
        check(expected==[{k:str(v) for k,v in row.items()} for row in results],'saved totals')
        raise SystemExit
    with (args.out/'totals.csv').open('x',newline='') as out:
        w=csv.DictWriter(out,results[0].keys(),lineterminator='\n')
        w.writeheader()
        w.writerows(results)
