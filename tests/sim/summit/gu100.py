#!/usr/bin/env python3
"""Reproduce the two RV64GC 100-iteration teaching images and time RTL retirement.

Supply a clean EEMBC v1.02 checkout and the chapter's riscv_baremetal
port. No benchmark or toolchain downloads. No official score is produced.
"""
import argparse
import hashlib
import json
from pathlib import Path
import re
import shlex
import subprocess as sp
import tempfile

HERE = Path(__file__).resolve().parent / 'workloads'
REV = '96a71e474305e2ba177bcc5427a46f5429582bc8'
CASES = {
    'gzu': ('ab029e36e90c2812b3b1f469e66a67d22a56c276cd8944a1334987a0c8fdbdce',
            [0xe9f5, 0xe714, 0x1fd7, 0x8e3a, 0x988c], 34373579, 11905, 34371243),
    'gzu-validation': ('930d912f9202715efd2cbd2ffcef7ec8f6b22c9006d4b13972b95f83b8e3eef9',
                       [0x18f2, 0xe3c1, 0x0747, 0x8d84, 0x844d], 34367274, 11978, 34364941),
}
CC = 'riscv64-unknown-elf-gcc'


def require(ok, reason):
    if not ok:
        raise ValueError(reason)


def sha(file):
    return hashlib.sha256(file.read_bytes()).hexdigest()


def run(folder, *args):
    print(shlex.join(map(str, args)), flush=True)
    return sp.check_output(args, cwd=folder, text=True, timeout=180)


def build(source, port, folder, key):
    image, crc, *_ = CASES[key]
    require(run(source, 'git', 'rev-parse', 'HEAD').strip() == REV, 'wrong v1.02 commit')
    require(not run(source, 'git', 'status', '--porcelain'), 'modified benchmark tree')
    print(run(source, 'md5sum', '-c', 'coremark.md5'))
    h, c = port/'core_portme.h', port/'core_portme.c'
    require(sha(c) == 'ee44dfecb836c5bf85c30ed15c3ac7338207ef330e350e369382050e8c6deea8',
            'unexpected chapter port')
    # Accept the original port or its identically sourced GU performance header.
    require(sha(h) in ('a9e3a2d001fd45eb434bdfec5360d22ba16841e8c727cd09fec12a3709716dc3',
                       'd7077da54682cd1240dae38626169625408b4f39876b22529c62da069de34f45'),
            'unexpected port header')
    version = run(folder, CC, '--version').splitlines()[0]
    text = h.read_text().replace('LLVM/Clang 21', version)
    text = text.replace('-O1 -march=rv32i -mabi=ilp32', '-O3 -funroll-loops -march=rv32i_zmmul -mabi=ilp32')
    text = text.replace('rv32i_zmmul -mabi=ilp32', 'rv64gc -mabi=lp64d -mcmodel=medany')
    text = text.replace('typedef ee_u32         ee_ptr_int;', 'typedef __UINTPTR_TYPE__ ee_ptr_int;')
    if key.endswith('-validation'):
        text = text.replace('#define PERFORMANCE_RUN 1', '#define VALIDATION_RUN 1')
    (folder/h.name).write_text(text)
    (folder/c.name).write_text(c.read_text().split('int ee_printf(')[0] +
                              '_Static_assert(sizeof(ee_ptr_int) == sizeof(void *), "pointer width");\n')
    harness = (HERE/'check-crcs.c').read_text().replace('one RV64 functional iteration','100 RV64 iterations')
    for bit, value in enumerate(crc):
        harness, n = re.subn(rf'check\({1<<bit}, ([^;]*?), 0x[a-f0-9]+\);',
                             lambda m: f'check({1<<bit}, {m[1]}, 0x{value:04x});', harness)
        require(n == 1, 'incomplete CRC harness')
    (folder/'check.c').write_text(harness)
    units = [HERE/'coremark.S', *(source/f'core_{s}.c' for s in ('list_join','main','matrix','state','util')),
             folder/c.name, folder/'check.c']
    flags = ['-march=rv64gc','-mabi=lp64d','-mcmodel=medany','-ffreestanding','-fno-builtin',
             '-nostdlib','-DITERATIONS=100','-DTOTAL_DATA_SIZE=2000','-O3','-funroll-loops']
    run(folder, CC, *flags, '-I', folder, '-I', source, '-c', *units)
    run(folder, 'ld.lld', '-m', 'elf64lriscv', '-T', HERE/'link.ld',
        *(f'{unit.stem}.o' for unit in units), '-o', 'code.elf')
    require(sha(folder/'code.elf') == image, 'ELF differs from the study, check GCC 14.2 and LLD 21.1.8')
    run(folder, 'spike', '-m256', '--isa=rv64gc', '--priv=msu', 'code.elf')
    (folder/'build.json').write_text(json.dumps(dict(key=key, image=image, compiler=version, flags=flags,
                                           revision=REV, expected=crc), indent=2)+'\n')


def reference(folder, elf, events, hart, jobs):
    """Forward the complete application and drain any post-HTIF park loop."""
    spike = sp.Popen(['spike','-m256','--isa=rv64gc','--priv=msu','--log-commits',
                      '--log=/dev/stdout',elf], stdout=sp.PIPE)
    jobs.append(spike)
    bound = sp.Popen([folder/'bound',str(events),hex(0x80000000+(hart<<24))],
                     stdin=spike.stdout, stdout=sp.PIPE)
    jobs.append(bound)
    spike.stdout.close()
    return bound.stdout


def measure(sim, folder, key):
    image, _, count, begin, end = CASES[key]
    elf = folder/'code.elf'
    require(sha(elf) == image, 'unrecognized ELF or timer markers')
    # PC 0x800016f0 calls start_time. Include its return PC up to and
    # including the call to stop_time. A shared edge counts only once.
    with tempfile.TemporaryDirectory(dir=folder) as tmp:
        tmp = Path(tmp)
        run(tmp, 'c++', '-O2', '-std=c++17', HERE/'timer.cpp', '-o', 'timer')
        run(tmp, 'c++', '-O2', '-std=c++17', HERE/'bound.cpp', '-o', 'bound')
        with (folder/'rtl.log').open('w') as log, (folder/'roi.txt').open('w') as roi:
            # Anonymous pipes bound memory and disk usage. The driver checks
            # Spike up to the first successful HTIF store, including setup.
            processes = []
            try:
                stream = reference(tmp,elf,count,0,processes)
                dut = sp.Popen([sim,'--elf',elf,'--spike','/dev/stdin','--trace','/dev/stdout',
                                '--cycles','120000000','--progress','500000'], stdin=stream, stdout=sp.PIPE, stderr=log)
                processes.append(dut)
                stream.close()
                meter = sp.Popen([tmp/'timer'], stdin=dut.stdout, stdout=roi)
                processes.append(meter)
                dut.stdout.close()
                for process in reversed(processes):
                    status = process.wait(timeout=21600)
                    require(status == 0, f'{process.args} returned {status}')
            finally:
                for process in processes:
                    if process.poll() is None:
                        process.kill()
                    process.wait()
    log = (folder/'rtl.log').read_text()
    roi = (folder/'roi.txt').read_text()
    def number(field, data):
        return int(re.findall(rf'\b{field}=(\d+)',data)[-1])
    require(number('matched',log)==number('retired',log)==number('records',roi)==count, 'stream length')
    require(number('traps',log)==0 and number('exit',log)==1, 'trap or failed CRC')
    require(number('begin',roi)==begin and number('end',roi)==end and
            number('timed',roi)==end-begin, 'timer boundaries')
    print(key, sha(sim), roi, flush=True)


if __name__ == '__main__':
    parser = argparse.ArgumentParser()
    parser.add_argument('--out', required=True, type=Path)
    parser.add_argument('--source', type=Path, help='unmodified EEMBC v1.02 directory')
    parser.add_argument('--port', type=Path, help='chapter riscv_baremetal directory')
    parser.add_argument('--sim', type=Path, help='direct-memory VSummitSystem')
    parser.add_argument('--case', choices=CASES)
    args = parser.parse_args()
    require(bool(args.source)==bool(args.port) and (args.sim or args.source), 'select build and/or measure')
    for key in [args.case] if args.case else CASES:
        out = args.out.resolve()/key
        out.mkdir(parents=True,exist_ok=True)
        if args.source:
            build(args.source.resolve(),args.port.resolve(),out,key)
        if args.sim:
            measure(args.sim.resolve(),out,key)
