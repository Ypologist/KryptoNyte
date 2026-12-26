#!/usr/bin/env python3
"""Compare independent arithmetic packets and RAW chains on one RV64GC window."""
from argparse import ArgumentParser
from collections import Counter
import csv
from hashlib import sha256
from pathlib import Path
import re
import subprocess as sp

from regression import FIX, run, compare

# Initial a, b, expected result after 64 dependent instructions.
# For MULHU, high(a * (2**64-1)) is a-1 while a is nonzero.
integers = {
    'add': (7,0,7), 'mul': (7,1,7), 'mulh': (-7,2,-1),
    'mulhsu': (-7,-1,-7), 'mulhu': (100,-1,36), 'mulw': (-7,1,-7),
    'div': (-7,1,-7), 'divu': (7,1,7), 'rem': (-7,13,-7), 'remu': (7,13,7),
    'divw': (-7,1,-7), 'divuw': (7,1,7), 'remw': (-7,13,-7), 'remuw': (7,13,7),
}
floating = ['fadd','fsub','fmul','fmadd','fmsub','fnmadd','fnmsub','fdiv','fsqrt']


def body(op, products=2, roots=1):
    if op in integers:
        a,b,answer = integers[op]
        slots = 8 if op == 'add' else products if op.startswith('mul') else 2
        init = [f'li s0,{a}',f'li s1,{b}']
        check = [f'li t0,{answer}', 'bne s0,t0,fail']
        independent = [f'{op} x{i+16},s0,s1' for i in range(slots)]
        chain = f'{op} s0,s0,s1'
    else:
        fn,fmt = op.split('.')
        slots = roots if fn in ('fdiv','fsqrt') else 6
        init = ['li s0,1',f'fcvt.{fmt}.w f0,s0',f'fcvt.{fmt}.w f1,s0',f'fcvt.{fmt}.w f2,zero']
        # Absolute value remains one. The two negated operations alternate signs.
        args = {'fadd':'f0,f2','fsub':'f0,f2','fmul':'f0,f1','fdiv':'f0,f1',
                'fsqrt':'f0'}.get(fn,'f0,f1,f2')
        independent = [f'{op} f{i+16},{args},rne' for i in range(slots)]
        chain = f'{op} f0,{args},rne'
        check = [f'feq.{fmt} t0,f0,f1','beqz t0,fail','csrr t0,fflags','bnez t0,fail']
    # Every parallel packet is one 32-byte response. Serialized FP uses one
    # operation per group without padding to avoid charging unrelated restarts.
    if slots > 1:
        independent.extend('addi t6,zero,9' for _ in range(8-slots))
    code = ['.option norvc','.option norelax','.section .text.init,"ax"',
            '.global _start,tohost,fromhost,stream,chain,verify','_start:',
            'li t0,0x6000','csrs mstatus,t0',*init,'fence.i','stream:',
            '.rept 64',*independent,'.endr','fence.i','chain:',
            '.rept 64',chain,'.endr','verify:',*check,'li t0,1','j out',
            'fail:','li t0,3','out:','la t1,tohost','sd t0,0(t1)','1: j 1b',
            '.section .tohost,"aw"','.balign 8','tohost: .dword 0','fromhost: .dword 0']
    return '\n'.join(code)+'\n',slots,len(independent)


def intervals(points):
    return ' '.join(f'{n}x{k}' for k,n in sorted(Counter(b-a for a,b in zip(points,points[1:])).items()))


def measure(op, sim, out, pooled=False, shoal=False):
    source,slots,words = body(op, 4 if pooled else 2, 2 if shoal else 1)
    asm,elf,ref,trace,log = [out/(op+'.'+ext) for ext in ('S','elf','ref','trace','log')]
    asm.write_text(source)
    run('clang','--target=riscv64-unknown-elf','-march=rv64gc','-mabi=lp64d',
        '-nostdlib','-fuse-ld=lld',f'-Wl,-T,{FIX/"link.ld"}',asm,'-o',elf)
    run('spike','--isa=rv64gc','--priv=msu','-m256','--log-commits',f'--log={ref}',elf)
    with log.open('w') as f:
        cmd = [sim,'--elf',elf,'--spike',ref,'--cycles','500000','--trace',trace]
        if pooled:
            cmd.append('--direct')
        sp.run(cmd,stderr=f,check=True,timeout=90)
    stats = log.read_text()
    if pooled:
        # Weave and later accounting groups have their own retired
        # field. Never replace architectural instret with a subset.
        total, = re.findall(r'^shared mode=direct check=0 .*$',stats,re.M)
        matched, = re.findall(r'^matched=\d+$',stats,re.M)
        hart, = re.findall(r'^hart=0 .*$',stats,re.M)
        stats = matched+' '+hart+' '+total
        assert re.search(r' retired=\d+,0 ',total)
        assert re.search(r' traps=0,0 ',total)
    info = dict(re.findall(r'(\w+)=(\d+)',stats))
    assert int(info['matched']) == int(info['retired']) == compare(ref,trace)
    assert info['traps']=='0' and info['exit']=='1'
    names = sp.check_output(['riscv64-unknown-elf-nm',elf],text=True)
    sym = {a[2]:int(a[0],16) for line in names.splitlines() if len(a:=line.split())==3}
    stream,chain,verify = (sym[k] for k in ('stream','chain','verify'))
    assert chain-stream==4*(64*words+1) and verify-chain==64*4
    events = [(int(row[3],16),int(row[0])) for row in (s.split() for s in trace.read_text().splitlines())]
    assert [pc for pc,_ in events if stream<=pc<verify] == list(range(stream,verify,4))
    cycles = dict(events)
    packets = [[cycles[stream+4*(i*words+j)] for j in range(slots)] for i in range(64)]
    dep = [cycles[chain+4*i] for i in range(64)]
    full = sum(len(set(g))==1 for g in packets)
    # A packed ROB can retire a suffix and the next prefix in the same
    # clock. Report partial groups instead of forcing aligned retirement.
    if full != 64 and not pooled:
        raise ValueError(f'{op} has {full} of 64 complete retirement groups')
    first = [r[0] for r in packets]
    span = packets[-1][-1]-first[0]+1
    # Use first-to-first spacing. Dividing 64 groups by the inclusive
    # span would omit almost a whole service interval for slow operations.
    assert first[-1] > first[0]
    return dict(operation=op, elf_sha256=sha256(elf.read_bytes()).hexdigest(),
                matched=info['retired'], total_cycles=info['cycles'],
                ops_per_group=slots, full_groups=full,
                independent_span=span, independent_rate=f'{slots*63/(first[-1]-first[0]):.8f}',
                group_gaps=intervals(first), chain_gaps=intervals(dep))


def main():
    p = ArgumentParser()
    p.add_argument('out',type=Path)
    p.add_argument('sim',type=Path,help='single-hart six-pipe RV64GC simulator')
    p.add_argument('--pooled',action='store_true',
                   help='one active Confluence hart, direct RAM and four products per group')
    p.add_argument('--shoal',action='store_true',
                   help='one active Shoal hart, pooled, two shared divide/sqrt starts')
    a=p.parse_args()
    a.pooled |= a.shoal
    a.out.mkdir(parents=True,exist_ok=True)
    rows=[]
    for op in list(integers)+[f'{fn}.{fmt}' for fmt in ['s','d'] for fn in floating]:
        rows.append(measure(op,a.sim,a.out,a.pooled,a.shoal))
        print(op,rows[-1]['group_gaps'],rows[-1]['chain_gaps'],flush=True)
    with (a.out/'rates.csv').open('w',newline='') as f:
        writer=csv.DictWriter(f,fieldnames=rows[0],lineterminator='\n')
        writer.writeheader()
        writer.writerows(rows)


if __name__=='__main__':
    main()
