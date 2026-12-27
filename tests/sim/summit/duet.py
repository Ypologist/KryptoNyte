#!/usr/bin/env python3
"""One or two disjoint, concurrently running GU100 jobs on Crest Twin."""
import argparse
from pathlib import Path
import re
import subprocess as sp
from elftools.elf.elffile import ELFFile
from gu100 import CC, CASES, HERE, reference, require, run, sha

# Each address is public to both harts. The second executable is relocated
# by 16 MiB and uses another stack. The benchmark translation units and
# their relative layout are identical. Only the loader/exit protocol differs.
START = """
.section .text.init,"ax"
.globl _start, tohost, fromhost
_start:
    bnez a0, other
    la t0, first
    jr t0
other:
    li a0, 0
    la t0, second
    jr t0
.section .tohost,"aw"
.balign 8
tohost: .dword 0
fromhost: .dword 0
.section .first,"ax"
first:
.incbin "job0.bin"
.section .second,"ax"
second:
.incbin "job1.bin"
"""
LAYOUT = """
OUTPUT_ARCH(riscv)
ENTRY(_start)
SECTIONS {
  .first 0x80000000 : { *(.first) }
  .second 0x81000000 : { *(.second) }
  .text 0x82000000 : { *(.text.init) }
  .tohost 0x82001000 : { *(.tohost) }
}
"""


def code(elf):
    with elf.open('rb') as f:
        return ELFFile(f).get_section_by_name('.text').data()


def assemble(assets, out, n):
    def cc(source, obj):
        run(out, CC, '-march=rv64gc','-mabi=lp64d','-mcmodel=medany','-c',source,'-o',obj)

    def link(script, obj, target):
        run(out,'ld.lld','-m','elf64lriscv','-T',script,obj,
            *(assets/f'core_{k}.o' for k in ('list_join','main','matrix','state','util','portme')),
            assets/'check.o','-o',target)

    original = code(assets/'code.elf')
    for hart in range(2):
        folder = out/f'job{hart}'
        folder.mkdir(exist_ok=True)
        ld = (HERE/'link.ld').read_text().replace('0x80000000',f'0x8{hart}000000').replace(
            '0x80040000',f'0x8{hart}040000')
        boot = (HERE/'coremark.S').read_text()
        if hart:
            boot = boot.replace('0x90000000','0x88000000')
        (folder/'link.ld').write_text(ld)
        (folder/'solo.S').write_text(boot)
        cc(folder/'solo.S',folder/'solo.o')
        link(folder/'link.ld',folder/'solo.o',folder/'solo.elf')
        solo = code(folder/'solo.elf')
        require(solo[0x10:]==original[0x10:], 'relocation changed the application')
        finish = """
.section .finish,"ax"
complete:
    sd a0, 0(t0)
    fence rw,rw
"""
        if hart:
            finish += "1: j 1b\n"
        else:
            if n==2:
                finish += """
    li t1, 0x81040000
1:  ld t2, 0(t1)
    beqz t2, 1b
    or a0, a0, t2
"""
            finish += """
    li t1, 0x82001000
    fence rw,rw
    sd a0, 0(t1)
2:  j 2b
"""
        boot = boot.replace('  sd a0, 0(t0)', '  jal zero, complete')
        script = ld.replace(' . += 0x1000;', f' .finish 0x8{hart}080000 : {{ *(.finish) }}\n . += 0x1000;')
        (folder/'duet.ld').write_text(script)
        (folder/'job.S').write_text(boot+finish)
        cc(folder/'job.S',folder/'job.o')
        elf = folder/'job.elf'
        link(folder/'duet.ld',folder/'job.o',elf)
        linked = code(elf)
        require(linked[:0x4a]==solo[:0x4a] and linked[0x4e:]==solo[0x4e:],
                'post-CRC jump moved code')
        run(out,'riscv64-unknown-elf-objcopy','-O','binary',elf,f'job{hart}.bin')
    (out/'start.S').write_text(START)
    (out/'start.ld').write_text(LAYOUT)
    cc('start.S','start.o')
    run(out,'ld.lld','-m','elf64lriscv','-T','start.ld','start.o','-o','both.elf')
    run(out,'c++','-std=c++17','-O2',HERE/'streams.cpp','-o','streams')
    run(out,'spike','-m256',f'-p{n}','--isa=rv64gc','--priv=msu','both.elf')
    print('harts',n,'image',sha(out/'both.elf'),flush=True)


def measure(sim,out,n,key,host_timeout=21600):
    jobs = []
    try:
        run(out, 'c++', '-O2', '-std=c++17', HERE/'bound.cpp', '-o', 'bound')
        refs = [reference(out, out/f'job{i}/solo.elf', CASES[key][2], i, jobs)
                for i in range(n)]
        pipes = tuple(stream.fileno() for stream in refs)
        with (out/'rtl.log').open('w') as log, (out/'roi.txt').open('w') as roi:
            model = sp.Popen([sim,'--elf',out/'both.elf','--harts',str(n),'--cycles','140000000',
                              '--trace','/dev/stdout','--progress','500000'],stdout=sp.PIPE,stderr=log)
            jobs.append(model)
            check = sp.Popen([out/'streams',*(f'/dev/fd/{fd}' for fd in pipes)],pass_fds=pipes,
                              stdin=model.stdout,stdout=roi)
            jobs.append(check)
            for job in jobs[:-1]:
                job.stdout.close()
            for job in reversed(jobs):
                status = job.wait(timeout=host_timeout)
                require(status==0, f'{job.args} returned {status}')
    finally:
        for job in jobs:
            if job.poll() is None:
                job.kill()
            job.wait()
    rows = (out/'roi.txt').read_text().splitlines()
    _,_,records,begin,end = CASES[key]
    require(len(rows)==n+1 and all(f'body={records-6} begin={begin} end={end} ' in r
            for r in rows[:n]),'reference counts or timing bounds')
    status = (out/'rtl.log').read_text()
    require('traps=0,0 ' in status and 'exit=1 visible=1' in status, 'CRC or trap')
    if n==2:
        require(int(re.search(r' mixed=(\d+)',status)[1])>0,'no simultaneous issue')
    print(*rows,sep='\n')


if __name__=='__main__':
    p = argparse.ArgumentParser()
    p.add_argument('--images',required=True,type=Path,help='gu100.py build directory')
    p.add_argument('--case',choices=CASES,default='gzu')
    p.add_argument('--out',required=True,type=Path)
    p.add_argument('--harts',required=True,type=int,choices=(1,2))
    p.add_argument('--sim',type=Path)
    p.add_argument('--host-timeout',type=int,default=21600,metavar='SECONDS',
                   help='wall time per child wait (default 21600), independent of simulated clocks')
    args = p.parse_args()
    if args.host_timeout <= 0:
        p.error('--host-timeout must be positive')
    root = args.images.resolve()/args.case
    require(sha(root/'code.elf')==CASES[args.case][0],'unrecognized reference')
    folder = args.out.resolve()
    folder.mkdir(exist_ok=True,parents=True)
    assemble(root,folder,args.harts)
    if args.sim:
        measure(args.sim.resolve(),folder,args.harts,args.case,args.host_timeout)
