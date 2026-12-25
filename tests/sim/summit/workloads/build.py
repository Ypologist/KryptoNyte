#!/usr/bin/env python3
"""Locally rebuild a matched RV64GC suite. Only startup code is shipped."""
import argparse
from hashlib import sha256
from pathlib import Path
import shlex
import subprocess

HERE = Path(__file__).resolve().parent
EMBENCH = '0466a18e4f6b47e19598d7c6ba72916d54b68f65'
FIR = 'e2f946f35ca3d19edef343b6f93d8e96f0ed4e8e2b7a00fe31de9a8024399c2d'
NAMES = ('aha-mont64 crc32 cubic edn huffbench matmult-int minver nbody nettle-aes '
         'nettle-sha256 nsichneu picojpeg qrduino sglib-combined slre st statemate ud wikisort').split()


def verify(file, digest):
    if sha256(file.read_bytes()).hexdigest() != digest:
        raise SystemExit(f'input differs: {file}')


def program(name, options):
    out = options.output / name
    out.mkdir(parents=True, exist_ok=True)
    elf = out / 'code.elf'
    flags = []
    libs = []
    if name in ('coremark', 'dhrystone'):
        root = options.originals
        for row in (HERE / 'originals.txt').read_text().splitlines():
            path, digest = row.split()
            verify(root / path, digest)
        if name == 'dhrystone':
            d = (root / 'dhrystone/dhrystone_baremetal.c').read_text()
            head = d.index('#define TOHOST_ADDR 0x80040000')
            body = d.index('__attribute__((used, noinline))\nvoid dhrystone_main(void)', head)
            port = out / 'dhrystone_rv64.c'
            port.write_text(d[:head] + '#define TOHOST_ADDR 0x80040000\n\n' + d[body:])
            src = [HERE / 'dhrystone.S', port]
        else:
            cm = root / 'coremark'
            port = out / 'core_portme_rv64.c'
            text = (cm / 'riscv_baremetal/core_portme.c').read_text()
            header = (cm / 'riscv_baremetal/core_portme.h').read_text()
            ptr = 'typedef ee_u32         ee_ptr_int;'
            if header.count(ptr) != 1:
                raise ValueError('unexpected port type')
            (out / 'core_portme.h').write_text(header.replace(ptr,'typedef __UINTPTR_TYPE__ ee_ptr_int;'))
            port.write_text(text[:text.index('int ee_printf(')] +
                            '\n_Static_assert(sizeof(ee_ptr_int) == sizeof(void *), "pointer width");\n')
            flags = ['-I', out, '-I', cm, '-I', cm / 'riscv_baremetal', '-DITERATIONS=1']
            src = [HERE / 'coremark.S', HERE / 'check-crcs.c', *[cm / f'core_{x}.c' for x in
                   ['list_join', 'main', 'matrix', 'state', 'util']], port]
    else:
        pico = options.libs / 'picolibc/riscv64-unknown-elf'
        lib = pico / 'lib/rv64iafd/lp64d'
        libs = ['-Wl,--start-group', lib / 'libm.a', lib / 'libc.a',
                options.libs / 'gcc/riscv64-unknown-elf/14.2.0/rv64iafd/lp64d/libgcc.a', '-Wl,--end-group']
        src = [HERE / 'start.S']
        if name == 'fir':
            verify(options.fir, FIR)
            src.append(options.fir)
        else:
            root = options.embench
            rev = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=root, text=True)
            if rev.strip() != EMBENCH or subprocess.check_output(
                    ['git', 'status', '--porcelain', '--', 'src', 'support', 'config'], cwd=root):
                raise SystemExit('expected a clean pinned Embench-IoT tree')
            support = root / 'support'
            flags = ['-isystem', pico / 'include', '-I', support,
                     '-I', root / 'config/riscv32/boards/ri5cyverilator',
                     '-Wno-unknown-attributes', '-DCPU_MHZ=1', '-DWARMUP_HEAT=1']
            src += [support / f'{file}.c' for file in ['main', 'beebsc', 'board']]
            src += sorted((root / 'src' / name).glob('*.c'))
    cmd = ['clang', '--target=riscv64-unknown-elf', '-march=rv64gc', '-mabi=lp64d',
           '-mcmodel=medany', '-O1', '-ffreestanding', '-fno-builtin', '-nostdlib',
           '-fuse-ld=lld', '-Wl,-T,' + str(HERE / 'link.ld'), '-Wl,--gc-sections',
           '-Wno-macro-redefined', *flags, *src, *libs, '-o', elf]
    print(shlex.join(map(str, cmd)), flush=True)
    subprocess.run(cmd, check=True)
    print(name, sha256(elf.read_bytes()).hexdigest(), flush=True)


if __name__ == '__main__':
    parser = argparse.ArgumentParser()
    for key in ('output', 'libs', 'embench', 'fir', 'originals'):
        parser.add_argument('--' + key, type=Path, required=True)
    parser.add_argument('--only', choices=['coremark', 'dhrystone', 'fir', *NAMES])
    opts = parser.parse_args()
    for tool in ['clang', 'ld.lld']:
        if '21.1.8' not in subprocess.check_output([tool, '--version'], text=True):
            raise SystemExit(f'expected version 21.1.8 of {tool}')
    for name in ['coremark', 'dhrystone', 'fir', *NAMES]:
        if not opts.only or opts.only==name:
            program(name, opts)
