"""Build validated hard-double Embench images. Reuse the Flow32 source manifest."""
import json
import os
from pathlib import Path
import sys
import subprocess

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / 'issue_study/d7mul'))
import build

PROGRAMS = ('cubic', 'minver', 'nbody', 'st', 'wikisort')
ISA = 'rv32ifd_zicsr_zmmul'


def generate(chapter, out):
    out.mkdir(exist_ok=True, parents=True)
    build.inputs(chapter)
    suite = Path(os.environ['EMBENCH'])
    pico = Path(os.environ['PICOLIBC'])
    lib = pico / 'lib/rv32ifd/ilp32d'
    gcc = Path(build.run('riscv64-unknown-elf-gcc', '-march=rv32ifd', '-mabi=ilp32d',
                         '-print-libgcc-file-name'))
    assert 'rv32ifd/ilp32d' in str(gcc)
    boot = out / 'start-fp.S'
    init = (build.HERE.parent / 'start.S').read_text()
    boot.write_text(init.replace('_start:\n', '_start:\n    lui t0, 2\n    csrs mstatus, t0\n'))
    build.ISA['fd'] = ISA
    (out / 'libraries.json').write_text(json.dumps({
        path.name:build.sha(path) for path in [lib/'libm.a',lib/'libc.a',gcc,boot]}, indent=2))
    for name in PROGRAMS:
        src = build.sources(name, gcc)
        for opt in ['o1', 'o3']:
            folder = out / opt / name / 'fd'
            folder.mkdir(exist_ok=True, parents=True)
            elf, img = folder/'code.elf', folder/'code.bin'
            common = ['-' + opt.upper(), '-ffp-contract=off']
            build.run('clang', *common, '-fno-builtin', '-I', suite/'support', '-I',
                      suite/'config/native/boards/default', *src[6:9], *src[10:-5],
                      '-lm', '-o', folder/'native')
            build.run(folder/'native')
            build.run('clang', '--target=riscv32', '-march='+ISA, '-mabi=ilp32d',
                      '-ffreestanding', '-fno-builtin', '-nostdlib', '-fuse-ld=lld',
                      '-Wno-macro-redefined', '-T', Path(os.environ['ORIGINAL'])/'bench.ld',
                      *common, *src[:9], boot, *src[10:-5], '-Wl,--start-group', lib/'libm.a',
                      lib/'libc.a', gcc, '-Wl,--end-group', '-o', elf)
            build.run('llvm-objcopy-21', '-O', 'binary', elf, img)
            attrs = build.run('readelf', '-Ah', elf)
            assert 'double-float ABI' in attrs and 'rv32i2p1_f2p2_d2p2_zicsr2p0_zmmul1p0' in attrs, attrs
            (folder/'attributes.txt').write_text(attrs+'\n')
            retired = build.reference(folder, 'fd', 0x80040000, 1)
            v = dict(name=name, opt=opt, isa=ISA, sha256=build.sha(img),
                     retired=retired, tohost=0x80040000, expected=1)
            (folder/'build.json').write_text(json.dumps(v, indent=2)+'\n')
            print('PASS', v, flush=True)


if __name__ == '__main__':
    try:
        generate(*map(Path, sys.argv[1:]))
    except subprocess.CalledProcessError as e:
        print(e.output)
        raise
