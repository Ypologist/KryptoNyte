#!/usr/bin/env python3
"""Check whole-aperture admission, rule changes and translated fallback."""
from argparse import ArgumentParser
from collections import Counter
from pathlib import Path
import re
import subprocess as sp
from regression import FIX, compare, run


def probe(mode, first, cfg):
    # Count retirements in a dependency-free region. Check that the uniform
    # case really widens and the conservative case stays at one per edge.
    return f"""
.option norvc
.option norelax
.section .text.init,"ax"
.globl _start,tohost,fromhost,begin_probe,end_probe
_start:
    la t0, handler
    csrw mtvec, t0
    li t0, {first}
    csrw pmpaddr0, t0
    la t0, word
    srli t0, t0, 2
    csrw pmpaddr1, t0
    li t0, {cfg}
    csrw pmpcfg0, t0
    sfence.vma
    li t0, 0x1800
    csrc mstatus, t0
    li t0, {mode << 11}
    csrs mstatus, t0
    la t0, begin_probe
    csrw mepc, t0
    mret
begin_probe:
    .rept 32
    addi s0, zero, 1
    .endr
end_probe:
    la t0, word
    lw t2, 0(t0)
    ecall
handler:
    li a0, 3
    csrr t0, mcause
    li t1, {mode+8}
    bne t0, t1, finish
    li t1, 77
    bne t2, t1, finish
    li a0, 1
finish:
    la t0, tohost
    sd a0, 0(t0)
1:  j 1b
.section .tohost,"aw"
.balign 8
tohost: .dword 0
fromhost: .dword 0
word: .dword 77
"""


end_test = """
.option norvc
.section .text.init,"ax"
.globl _start,tohost,fromhost
_start:
    li t0, 0x8ffffffe
    li t1, 0x8082  # c.jr ra
    sh t1, 0(t0)
    fence.i
    jalr ra, 0(t0)
    la t0, tohost
    li t1, 1
    sd t1, 0(t0)
1:  j 1b
.section .tohost,"aw"
.balign 8
tohost: .dword 0
fromhost: .dword 0
"""

# Keep the control fixture unchanged. Establish permissions for S-mode
# fetches and page-table walks on an implementation with actual PMP.
setup = """
.section .text.init,"ax"
.globl _start
_start:
    li t0, 0x21ffffff
    csrw pmpaddr0, t0
    li t0, 0x1f
    csrw pmpcfg0, t0
    sfence.vma
    j enter_vm
"""


def exercise(name, src, *, width=None, cause=(), vm=False):
    folder = args.output / name
    folder.mkdir(exist_ok=True, parents=True)
    code = folder / 'test.S'
    code.write_text(src)
    target = ['clang', '--target=riscv64-unknown-elf', '-march=rv64gc', '-mabi=lp64d', '-c']
    objects = [code.with_suffix('.o')]
    run(*target, code, '-o', objects[0])
    if vm:
        objects.append(folder / 'vm.o')
        run(*target, '-D_start=enter_vm', args.resources / 'sv39.S', '-o', objects[-1])
    elf, ref = folder/'test.elf', folder/'spike.log'
    run('ld.lld', '-T', FIX/'link.ld', *objects, '-o', elf)
    isa = 'rv64gc_svadu' if vm else 'rv64gc'
    sp.run(['spike','-m256',f'--isa={isa}','--priv=msu','--log-commits',f'--log={ref}',elf],
           check=True,timeout=10)
    symbols = {s:int(x,16) for x,kind,s in (line.split() for line in
               sp.check_output(['riscv64-unknown-elf-nm',elf],text=True).splitlines())}
    for design, sim in enumerate(args.sim):
        for w in (0,5):
            prefix = folder / f'dut{design}-{w}'
            trace = prefix.with_suffix('.trace')
            with prefix.with_suffix('.log').open('w') as log:
                sp.run([sim,'--elf',elf,'--harts','1','--wait',str(w),'--trace',trace,
                        '--cycles','80000','--spike',ref],stderr=log,check=True,timeout=60)
            logtext = prefix.with_suffix('.log').read_text()
            count = compare(ref,trace)
            assert count and f'matched={count}\n' in logtext and 'exit=1 ' in logtext
            causes = tuple(int(x,16) for x in re.findall(r'\bcause=([0-9a-f]+)',logtext))
            assert causes == cause, (name,causes,cause)
            events = [line.split() for line in trace.read_text().splitlines()]
            if args.single_retire:
                assert max(Counter(e[0] for e in events).values()) == 1
            if width is not None:
                times = Counter(row[0] for row in events if
                                symbols['begin_probe'] <= int(row[3],16) < symbols['end_probe'])
                peak = max(times.values())
                assert sum(times.values()) == 32 and (peak > 1) == (width and not args.single_retire), (name,peak)
            elif name=='change':
                sup = [(int(e[3],16),e[0]) for e in events if e[2]=='1']
                for symbol in ('s_start','s_repeat'):
                    cycles = Counter(c for pc,c in sup if symbols[symbol] <= pc < symbols[symbol]+64)
                    assert sum(cycles.values())==16 and (max(cycles.values()) > 1) == (not args.single_retire)
                assert all(pc!=symbols['deny_store'] for pc,_ in sup)
            elif name=='end':
                assert sum(int(e[3],16)==0x8ffffffe for e in events)==1
            print(name,design,w,count,causes,peak if width is not None else '-',flush=True)


if __name__ == '__main__':
    p = ArgumentParser()
    p.add_argument('output',type=Path)
    p.add_argument('sim',type=Path,nargs='+')
    p.add_argument('--resources',type=Path,default=FIX,help='control test resources with sv39.S')
    p.add_argument('--single-retire', action='store_true', help='require exactly one event per occupied clock on a protected hart')
    args = p.parse_args()
    exercise('change',(FIX/'guard.S').read_text(),cause=(9,7,9,9))
    exercise('end',end_test)
    exercise('vm',setup,vm=True,cause=(15,))
    # The load is legal throughout. The question is whether the first
    # grant certifies the entire aperture for all three access kinds.
    for name,mode,addr,cfg,wide in [
        ('off',3,0,0,True),
        ('s-full',1,0x21ffffff,0x1f,True),
        ('u-full',0,0x21ffffff,0x1f,True),
        ('s-tor',1,0x24000000,0x0f,True),
        ('s-short-tor',1,0x23ffffff,0x0f,False),
        ('s-half',1,0x20ffffff,0x1f,False),
        ('m-unlocked',3,0x21ffffff,0x1d,True),
        ('m-locked-rwx',3,0x21ffffff,0x9f,True),
        ('s-first',1,0x21ffffff,0x981f,True),
    ]:
        exercise(name,probe(mode,addr,cfg),width=wide,cause=(mode+8,))
