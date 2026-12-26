#!/usr/bin/env python3
"""Force an accepted early read to go stale before retirement on Crest Twin."""
import os
import re
import subprocess as sp
from pathlib import Path
from argparse import ArgumentParser
from regression import FIX, run

SOURCE = """
.option norvc
.option norelax
.section .text.init,"ax"
.globl _start, tohost, fromhost
_start:
    la s0, shared
    bnez a0, writer
    li s1, 12345
    li s2, 3
    div s3, s1, s2
    div s3, s3, s2
    ld t2, 0(s0)
    addi t3, t2, 1
    sd t3, 8(s0)
    fence rw,rw
    ld t4, 8(s0)
    bne t4, t3, error
    li t0, 1
    j publish
error:
    li t0, 3
publish:
    la t1, tohost
    sd t0, 0(t1)
park: j park
writer:
    li t5, 64
    .rept 72
    addi t5, t5, 1
    .endr
    sd t5, 0(s0)
    j park
.section .tohost,"aw"
.balign 8
tohost: .dword 0
fromhost: .dword 0
.section .data,"aw"
.balign 64
shared: .dword 0,0
"""


def check(cond, message):
    if not cond:
        raise RuntimeError(message)


def main():
    parser = ArgumentParser()
    parser.add_argument('sim',type=Path)
    parser.add_argument('out',type=Path)
    args = parser.parse_args()
    args.out.mkdir(parents=True, exist_ok=True)
    src, elf = args.out/'stale.S', args.out/'stale.elf'
    src.write_text(SOURCE)
    run('clang','--target=riscv64-unknown-elf','-march=rv64gc','-mabi=lp64d',
        '-nostdlib','-fuse-ld=lld',f'-Wl,-T,{FIX / "link.ld"}',src,'-o',elf)
    # Spike may serialize the entire reader first. Both outcomes are legal
    # for this race. The timed hardware checks below require a specific order.
    run('spike','-p2','-m256','--isa=rv64gc','--priv=msu',elf)
    symbols = sp.check_output(['riscv64-unknown-elf-nm',elf],text=True)
    shared = int(re.search(r'^(\w+) \w shared$',symbols,re.M)[1],16)
    for delay in (0,5):
        trace = args.out/f'wait{delay}.txt'
        log = trace.with_suffix('.log')
        with log.open('w') as f:
            sp.run([args.sim,'--elf',elf,'--cycles','100000','--harts','2',
                    '--trace',trace,'--wait',str(delay)],stdout=f,stderr=f,
                   check=True,timeout=120,env=dict(os.environ,SUMMIT_REPLAY_LOG='1'))
        events = log.read_text()
        check('traps=0,0 ' in events and 'exit=1 visible=1' in events, 'unexpected trap or exit')
        commits = [line.split() for line in trace.read_text().splitlines()]
        def unique(hart, test):
            hit = [line for line in commits if line[1]==str(hart) and test(line)]
            check(len(hit)==1, f'unexpected retirement count {len(hit)}')
            return hit[0]
        def store(row):
            return int(row[4],16)&127==35 and (int(row[4],16)>>15)&31==8
        store1 = unique(1,store)
        store0 = unique(0,store)
        read = unique(0,lambda row: row[5]=='x7')
        value = unique(0,lambda row: row[5]=='x28')
        check(int(read[6],16)==136 and int(value[6],16)==137,'stale result escaped')
        early = int(re.search(r'^early h0 cycle=(\d+)',events,re.M)[1])
        replay = int(re.search(r'^read h0 cycle=(\d+) addr='+f'{shared:x} value=88$',events,re.M)[1])
        steps = [int(v) for v in re.findall(r'^step h0 cycle=(\d+)',events,re.M)]
        order = [early,int(store1[0]),replay,int(read[0]),int(store0[0])]
        check(early < order[1] and order==sorted(order) and any(order[1]<s<replay for s in steps),
              f'expected early hit, write, recovery, precise load and dependent store, got {order}')
        print(delay,order,steps)


if __name__=='__main__':
    main()
