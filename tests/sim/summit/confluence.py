#!/usr/bin/env python3
"""Full-width lending, mixed issue, local fault recovery and peer snoop tests."""
from argparse import ArgumentParser
from pathlib import Path
import os
import re
import subprocess as sp
from regression import FIX, run
from revalidate import SOURCE, check


def build(root, name, text):
    asm = root / (name+'.S')
    elf = asm.with_suffix('.elf')
    asm.write_text(text)
    run('clang', '--target=riscv64-unknown-elf', '-march=rv64gc', '-mabi=lp64d',
        '-nostdlib', '-fuse-ld=lld', f'-Wl,-T,{FIX/"link.ld"}', asm, '-o', elf)
    return elf


def execute(sim, elf, name, harts, wait, *options):
    log = elf.with_name(name+'.log')
    trace = log.with_suffix('.trace')
    with log.open('w') as fd:
        sp.run([sim, '--elf', elf, '--cycles', '150000', '--harts', str(harts),
                '--trace', trace, '--wait', str(wait), *options], check=True,
               stdout=fd, stderr=fd, timeout=300, env=dict(os.environ, SUMMIT_REPLAY_LOG='1'))
    return log.read_text(), [line.split() for line in trace.read_text().splitlines()]


BURST = """
    .irp i,2,3,4,5,6,7,8,9
    li s\\i,0
    .endr
    .rept 1200
    .irp i,2,3,4,5,6,7,8,9
    addi s\\i,s\\i,1
    .endr
    .endr
    li t1,1200
    .irp i,2,3,4,5,6,7,8,9
    bne s\\i,t1,fail
    .endr
"""

# Generate contention with unequal arithmetic latencies, an alias, a
# mispredicted branch chain and an exception confined to one hart.
MIX = """
    beqz a0,1f
    j products
1:
    # Check overlapping store/load aliases in little-endian memory.
    la s0,alias_word
    li t0,0x1122334455667788
    sd t0,0(s0)
    li t1,0xaabbccdd
    sw t1,4(s0)
    ld t2,0(s0)
    li t3,0xaabbccdd55667788
    bne t2,t3,fail
    lwu t2,4(s0)
    bne t2,t1,fail

    # A long, varied integer mix with data-dependent branches.
    li s2,0x7fffffff
    li s3,97
    li s4,0
    li t4,7919
    .rept 160
    divu s5,s2,s3
    mul s6,s5,s3
    add s4,s4,s6
    sub s2,s2,t4
    remu s7,s2,s3
    add s2,s2,s7
    .endr
    li t0,0
branch_check:
    addi t0,t0,1
    bltu t0,s3,branch_check
    li t1,97
    bne t0,t1,fail

    # Illegal instruction trap must be precise and remain local to this hart.
    la t0,trap_handler
    csrw mtvec,t0
    li s8,0x5a5a
    li s9,0
faulting_word:
    .word 0xffffffff
resume_after_trap:
    li t1,0x5a5a
    bne s8,t1,fail
    li t1,1
    bne s9,t1,fail
    j finish
trap_handler:
    csrr t0,mcause
    li t1,2
    bne t0,t1,fail
    csrr t0,mepc
    la t1,faulting_word
    bne t0,t1,fail
    li s9,1
    la t0,resume_after_trap
    csrw mepc,t0
    mret
products:
    li s2,3
    li s3,0
    .rept 900
    mul s4,s2,s2
    add s3,s3,s4
    addi s2,s2,1
    bltu s2,zero,fail
    .endr
"""


# Keep the sibling runnable but dependent on the divider for longer than
# the ALU payload. Use both port directions on the very same two-hart top.
def lending(hart):
    branch = 'beqz' if hart==0 else 'bnez'
    return f"""
    {branch} a0,fast
    li t1,987
    li t2,1
    .rept 48
    divu t1,t1,t2
    .endr
    li t2,987
    bne t1,t2,fail
    j finish
fast:
{BURST}"""


# Conditional outcomes depend on multiply results. Wrong-path arithmetic
# would accumulate invalid FP flags, change a register or publish a store.
# Meanwhile the peer streams good FMA and product results across ROB wraps.
CANCEL = """
    li t0,0x6000
    csrs mstatus,t0
    li t0,2
    fcvt.d.l f0,t0
    li t0,3
    fcvt.d.l f1,t0
    fmv.d.x f2,zero
    li t0,0x7ff0000000000000
    fmv.d.x f6,t0
    csrw fflags,zero
    la s2,alias_word
    li s3,0
    li s4,7
    li s5,5
    bnez a0,peer
    .rept 128
    mul s6,s4,s5
    bnez s6,1f
    fmadd.d f7,f6,f2,f0
    divu s3,s5,s4
    mul s3,s5,s4
    sd s6,0(s2)
1:  addi s3,s3,1
    .endr
    li t0,128
    bne s3,t0,fail
    ld t0,0(s2)
    bnez t0,fail
    j flags
peer:
    .rept 512
    fmadd.d f3,f0,f1,f2
    mul s6,s4,s5
    add s3,s3,s6
    .endr
    li t0,17920
    bne s3,t0,fail
    fcvt.l.d t0,f3
    li t1,6
    bne t0,t1,fail
flags:
    csrr t0,fflags
    bnez t0,fail
"""


def program(work, n):
    # Spike and RTL run the same ELF. Compare only up to the barrier,
    # then verify the two independent publication words and status.
    return f"""
.option norvc
.option norelax
.section .text.init,"ax"
.globl _start,tohost,fromhost
_start:
    addi s10,a0,17
{work}
finish:
    la t4,state
    slli t3,a0,4
    add t4,t4,t3
    sd s10,0(t4)
    li t0,1
    fence w,w
    sd t0,8(t4)
barrier:
    bnez a0,park
    la t4,state
    li t3,{n}
    li t2,17
next:
    ld t0,8(t4)
    beqz t0,next
    fence r,rw
    li t1,1
    bne t0,t1,fail
    ld t0,0(t4)
    bne t0,t2,fail
    addi t2,t2,1
    addi t4,t4,16
    addi t3,t3,-1
    bnez t3,next
    li t0,1
    j publish
fail:
    li t0,3
publish:
    la t1,tohost
    sd t0,0(t1)
park: j park
.section .tohost,"aw"
.balign 8
tohost: .dword 0
fromhost: .dword 0
.section .data,"aw"
.balign 64
state: .dword 0,0,0,0
alias_word: .dword 0
"""


def intervals(rows, elf, n):
    symbols = sp.check_output(['riscv64-unknown-elf-nm', elf], text=True)
    def pc(name):
        return int(re.search(r'^(\w+) \w '+name+'$', symbols, re.M)[1], 16)
    start, end = pc('_start'), pc('barrier')
    result = [[] for _ in range(n)]
    running = [False]*n
    seen = [0]*n
    for h, addr, *record in rows:
        if addr == end:
            if running[h]:
                seen[h] += 1
            running[h] = False
        if addr == start:
            check(not seen[h] and not running[h], 'unexpected restart')
            running[h] = True
        if running[h]:
            result[h].append((addr, *record))
    check(seen == [1]*n, 'incomplete payload')
    return result


def golden(path):
    for line in path.read_text().splitlines():
        m = re.match(r'core\s+(\d+): (\d) 0x(\w+) \(0x(\w+)\)(.*)', line)
        if m:
            h, mode, pc, insn, extra = m.groups()
            write = re.search(r'\b([xf]\d+)\s+0x(\w+)', extra)
            reg, data = write.groups() if write else ('x0','0')
            yield int(h), int(pc,16), mode, int(insn,16), reg, int(data,16)


def streams(sim, root, name, work, n):
    elf = build(root, name, program(work,n))
    ref = elf.with_suffix('.spike')
    run('spike', f'-p{n}', '-m256', '--isa=rv64gc', '--priv=msu', '--log-commits', f'--log={ref}', elf)
    expect = intervals(golden(ref), elf, n)
    for label, delay, options in [('direct',0,['--direct']), ('terrace',5,[])]:
        if name.startswith('lend') and delay:
            continue
        log, trace = execute(sim, elf, name+'-'+label, n, delay, *options)
        actual = intervals(((int(h), int(pc,16), mode, int(i,16), dest, int(v,16))
                            for _, h, mode, pc, i, dest, v, _ in trace), elf, n)
        for hart in range(n):
            check(expect[hart] == actual[hart], f'{name}: bad retirement stream h{hart}')
        total = re.search(r'^shared .*$', log, re.M)[0]
        check('exit=1 visible=1' in total and 'mode='+label in total, total)
        traps = '1,0' if name=='mixed' else '0,0'
        check('traps='+traps+' ' in total, total)
        if n==2:
            check(int(re.search(r' mixed=(\d+)', total)[1]) > 0, total)
        if not delay and work == BURST:
            for key in ('issueTotal', 'commitTotal'):
                bins = list(map(int,re.search('^'+key+r' (.*)$',log,re.M)[1].split()))
                check(len(bins)==9 and bins[8]>=1100*n, f'{key}: {bins}')
        if not delay and name=='mixed':
            grants = [int(x) for x in re.findall(r'mixedAbove4=(\d+)',log)]
            check(len(grants)==2 and min(grants)>0, f'no asymmetric sharing {grants}')
        if name.startswith('lend'):
            for kind in ('issue','retire'):
                key = kind+name[-1]
                bins = list(map(int,re.search('^'+key+r' (.*)$',log,re.M)[1].split()))
                check(len(bins)==9 and bins[8]>1000, f'{key}: {bins}')
        if name=='cancel':
            check(int(re.search(r'^hart=0 .* redirects=(\d+)',log,re.M)[1]) >= 32, total)
        print(name, label, 'matched', *map(len,actual), total)


def races(sim, root):
    # A same-word peer write must invalidate the completed load even
    # when it restores identical data. A different word must not.
    for name, start, offset in [('new',0,0), ('same',136,0), ('adjacent',136,16)]:
        src = SOURCE.replace('shared: .dword 0,0', f'shared: .dword {start},0,0')
        elf = build(root, name, src.replace('sd t5, 0(s0)', f'sd t5, {offset}(s0)'))
        run('spike','-p2','-m256','--isa=rv64gc','--priv=msu',elf)
        for reread in (False, True):
            for delay in (0,5):
                opts = ['--direct'] + (['--reread'] if reread else [])
                tag = f'{name}-{int(reread)}-{delay}'
                log, trace = execute(sim, elf, tag, 2, delay, *opts)
                check('exit=1 visible=1' in log and 'traps=0,0 ' in log, tag)
                early = int(re.search(r'^early h0 cycle=(\d+)',log,re.M)[1])
                writer, = [int(r[0]) for r in trace if r[1]=='1' and int(r[4],16)&127==35]
                read, = [r for r in trace if r[1]=='0' and r[5]=='x7']
                dep, = [r for r in trace if r[1]=='0' and r[5]=='x28']
                check(early < writer < int(read[0]), f'{tag}: invalid race order')
                check(int(read[6],16)==136 and int(dep[6],16)==137, tag)
                replay = int(re.search(r'^hart=0 .* replay=(\d+)',log,re.M)[1])
                check(replay == int(offset==0 and (not reread or start==0)), f'{tag}: replay={replay}')
                print(tag, early, writer, read[0], replay)


if __name__=='__main__':
    parser = ArgumentParser(description=__doc__)
    parser.add_argument('sim', type=Path)
    parser.add_argument('out', type=Path)
    parser.add_argument('--case', choices=['all','burst','mixed','races','cancel','lend'], default='all')
    args = parser.parse_args()
    args.out.mkdir(parents=True, exist_ok=True)
    if args.case in ('all','burst'):
        for which in (1,2):
            streams(args.sim, args.out, 'burst'+str(which), BURST, which)
    if args.case in ('all','mixed'):
        streams(args.sim, args.out, 'mixed', MIX, 2)
    if args.case in ('all','lend'):
        for which in (0,1):
            streams(args.sim, args.out, 'lend'+str(which), lending(which), 2)
    if args.case in ('all','cancel'):
        streams(args.sim, args.out, 'cancel', CANCEL, 2)
    if args.case in ('all','races'):
        races(args.sim, args.out)
