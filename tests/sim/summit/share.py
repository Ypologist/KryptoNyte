#!/usr/bin/env python3
"""Strong scaling on a fixed integer dot product. Each hart verifies its slice."""
from argparse import ArgumentParser
import csv
from pathlib import Path
import re
import subprocess as sp
from regression import FIX, run

p=ArgumentParser()
p.add_argument('out',type=Path)
p.add_argument('one',type=Path,help='hierarchy, eight issue slots')
p.add_argument('two',type=Path,help='spatial, four slots per hart')
args=p.parse_args()
args.out.mkdir(exist_ok=True,parents=True)

N=16384
def expected(start,end):
    return sum((i+1)*(2*i+1) for i in range(start,end))


def assembly(harts):
    per=N//harts
    init='\n'.join(f'    li x{i+18},0' for i in range(8))
    # Four pairs at a time. The eight partial sums break the recurrence.
    body=[]
    for group in range(2):
        for j in range(4):
            i=4*group+j
            body += [f'    ld x{5+j},{8*i}(x26)',f'    ld x{11+j},{8*i}(x27)']
        for j in range(4):
            body += [f'    mul x{5+j},x{5+j},x{11+j}']
        for j in range(4):
            acc=18+group*4+j
            body += [f'    add x{acc},x{acc},x{5+j}']
    reduce='\n'.join(f'    add x18,x18,x{i}' for i in range(19,26))
    loop='\n'.join(body)
    return f"""
.option norvc
.option norelax
.section .text.init,"ax"
.global _start,tohost,fromhost,kernel,checked
_start:
    la x26,a
    la x27,b
    li x28,{per*8}
    mul x29,x28,a0
    add x26,x26,x29
    add x27,x27,x29
    add x28,x28,x26
{init}
kernel:
{loop}
    addi x26,x26,64
    addi x27,x27,64
    bne x26,x28,kernel
{reduce}
    la t0,answers
    slli t1,a0,3
    add t0,t0,t1
    ld t2,0(t0)
    bne x18,t2,fail
checked:
    fence rw,w
    la t0,partial
    add t0,t0,t1
    sd x18,0(t0)
    bnez a0,park
.if {harts} == 2
wait:
    ld t1,8(t0)
    beqz t1,wait
    fence r,rw
    add x18,x18,t1
.endif
    li t3,{expected(0,N)}
    bne x18,t3,fail
    li t0,1
    j stop
fail:
    li t0,3
stop:
    la t1,tohost
    sd t0,0(t1)
park:
    j park
.section .tohost,"aw"
.balign 8
tohost: .dword 0
fromhost: .dword 0
partial: .dword 0,0
.section .data,"aw"
answers: .dword {expected(0,per)},{expected(per,N)}
.balign 64
a:
.set i,0
.rept {N}
    .dword i+1
    .set i,i+1
.endr
    .space 32
b:
.set i,0
.rept {N}
    .dword 2*i+1
    .set i,i+1
.endr
"""


def measure(sim,harts):
    stem=args.out/f'dot{harts}'
    src,elf=stem.with_suffix('.S'),stem.with_suffix('.elf')
    src.write_text(assembly(harts))
    run('clang','--target=riscv64-unknown-elf','-march=rv64gc','-mabi=lp64d',
        '-nostdlib','-fuse-ld=lld',f'-Wl,-T,{FIX / "link.ld"}',src,'-o',elf)
    run('spike','-m256',f'-p{harts}','--isa=rv64gc','--priv=msu',elf)
    nm=sp.check_output(['riscv64-unknown-elf-nm',elf],text=True)
    labels={name:int(addr,16) for addr,_,name in (line.split() for line in nm.splitlines())}
    begin,end=labels['kernel'],labels['checked']
    for lat,w in [(1,0),(8,0),(8,5)]:
        path=args.out/f'dot{harts}-{lat}-{w}.trace'
        with path.with_suffix('.log').open('w') as out:
            runargs=[sim,'--harts',str(harts),'--elf',elf,'--latency',str(lat),'--wait',str(w),
                     '--trace',path,'--cycles','2000000']
            sp.run(runargs,stderr=out,timeout=300,check=True)
        text=path.with_suffix('.log').read_text()
        stats={k:int(v) for k,v in re.findall(r'(\w+)=(\d+)',text)}
        assert 'traps=0,0 ' in text and 'exit=1 visible=1' in text
        if harts==2:
            assert stats['mixed']>0
        elapsed=[]
        mac=[]
        for h in range(harts):
            with path.open() as trace:
                rows=(line.split() for line in trace)
                work=[(int(r[0]),int(r[4],16)) for r in rows if int(r[1])==h and begin<=int(r[3],16)<end]
            # With a global kernel symbol LLVM may expand BNE to a
            # conditional skip and a direct JAL on each back edge.
            jumps=sum((op&0x7f)==0x6f for _,op in work)
            loops=N//harts//8
            assert jumps in (0,loops-1) and len(work)==loops*35+jumps+7+6
            products=sum(op&0xfe00707f==0x02000033 for _,op in work)
            assert products==N//harts
            elapsed.append(work[-1][0]-work[0][0]+1)
            mac.append(products)
        assert sum(mac)==N
        yield dict(harts=harts,beat=lat,wait=w,dots=N,answer=expected(0,N),
                   kernel0=elapsed[0],kernel1=elapsed[1] if harts==2 else '',
                   **{k:stats[k] for k in 'cycles mixed all8 fills l2 contended stalls mshr'.split()})


with (args.out/'summary.csv').open('w',newline='') as out:
    writer=None
    for n,sim in enumerate([args.one,args.two],1):
        for row in measure(sim,n):
            if writer is None:
                writer=csv.DictWriter(out,fieldnames=list(row),lineterminator='\n')
                writer.writeheader()
            print(row,flush=True)
            writer.writerow(row)
            out.flush()
