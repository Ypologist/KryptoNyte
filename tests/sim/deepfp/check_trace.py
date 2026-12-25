"""Check the full 13-word DeepNyteFp retirement stream, including store data and f0."""
from collections import Counter
import hashlib
import json
from pathlib import Path
import re
import struct
import subprocess
import sys

from helpers import classify

HERE = Path(__file__).resolve().parent
ISA = 'rv32ifd_zicsr_zmmul'
PREFIX = re.compile(rb'core\s+0: 3 0x([0-9a-f]+) \(0x([0-9a-f]+)\)(.*)')
WRITE = re.compile(rb' ([xf]\d+|c\d+_\w+) +0x([0-9a-f]+)')
MEM = re.compile(rb' mem 0x([0-9a-f]+)(?: 0x([0-9a-f]+))?')
RECORD = struct.Struct('<13I')


def digest(p):
    with p.open('rb') as f:
        return hashlib.file_digest(f,'sha256').hexdigest()


def verify(d):
    report = {k:int(v) for k,v in re.findall(r'(\w+)=(\d+)',(d/'rtl.log').read_text())}
    assert report['result'] == 1
    n = report['retired']
    assert (d/'rtl.raw').stat().st_size == n * RECORD.size
    if (d/'build.json').exists():
        build = json.loads((d/'build.json').read_text())
        assert n == build['retired'] and build['sha256'] == digest(d/'code.bin')
    else:
        build = dict(opt=d.parents[1].name,name=d.parent.name,isa=ISA,sha256=digest(d/'code.bin'))
    subprocess.run(['riscv64-unknown-elf-gcc','-march='+ISA,'-mabi=ilp32d','-nostartfiles',
                    '-nostdlib','-mno-relax','-Wl,-N,-Ttext=0x80080000,-Tdata=0x80000000',
                    HERE/'reset.S','-o','matched.elf'],cwd=d,check=True)
    (d/'matched.cmd').write_text('until pc 0 80000000\nwhile mem 80040000 0\nmem 80040000\nquit\n')
    cmd = ['spike','--isa='+ISA+'_zicclsm','--log-commits', '-m0x80000000:0x400000',
           '-d','--debug-cmd=matched.cmd','matched.elf']
    freq, mix = Counter(), Counter()
    started = False
    idx = flags = frm = 0
    last = None
    with subprocess.Popen(cmd,cwd=d,stderr=subprocess.STDOUT,stdout=subprocess.PIPE) as proc, \
            (d/'rtl.raw').open('rb') as raw:
        try:
            for line in proc.stdout:
                m = PREFIX.match(line)
                if not m:
                    continue
                pc = int(m[1],16)
                if not started and pc != 0x80000000:
                    continue
                started = True
                inst = int(m[2],16)
                op, f3 = inst & 127, inst >> 12 & 7
                rec = RECORD.unpack(raw.read(RECORD.size))
                idx += 1
                ctx = (idx,line.decode().strip(),tuple(map(hex,rec)))
                assert rec[:2] == (pc,inst),ctx
                freq[pc] += 1
                rd = data = 0
                fd = None
                for key, val in WRITE.findall(m[3]):
                    v = int(val,16)
                    if key.startswith(b'x'):
                        rd, data = int(key[1:]), v
                    elif key.startswith(b'f'):
                        assert int(key[1:]) == (inst >> 7 & 31),ctx
                        fd = v
                    elif key == b'c1_fflags':
                        flags = v
                    elif key == b'c2_frm':
                        frm = v
                    elif key == b'c3_fcsr':
                        flags,frm = v & 31,v >> 5
                assert rec[2:4] == (rd,data),ctx
                assert bool(rec[10] & 256) == (fd is not None),ctx
                if fd is not None:
                    assert fd == (rec[11] | rec[12]<<32),ctx
                if op in (7,39,67,71,75,79,83,115):
                    assert rec[10]&255 == (frm<<5 | flags),ctx
                    if op == 115:
                        mix['csr'] += 1
                    else:
                        fmt = 'd' if (f3 == 3 if op in (7,39) else inst & (1<<25)) else 's'
                        kind = 'load' if op == 7 else 'store' if op == 39 else 'compute'
                        mix[fmt+'_'+kind] += 1
                        if op in (67,71,75,79):
                            mix['fma'] += 1
                        if op == 83 and inst >> 27 in (3,11):
                            mix['divsqrt'] += 1
                if op in (3,35,7,39):
                    mem = MEM.search(m[3])
                    address = rec[4] if op in (3,35) else rec[7]
                    assert mem and address == int(mem[1],16),ctx
                    if op in (35,39):
                        size = 1<<f3
                        value = rec[6] if op==35 else rec[8] | rec[9]<<32
                        if op == 35:
                            assert rec[5] == (1<<size)-1,ctx
                        assert mem[2] and int(mem[2],16) == value & ((1<<(size*8))-1),ctx
                        last = (address,int(mem[2],16))
        except BaseException:
            proc.kill()
            raise
        assert proc.wait()==0 and idx == n and last == (0x80040000,1),(idx,n,last)
    (d/'frequencies').write_text(''.join(f'{k} {v}\n' for k,v in sorted(freq.items())))
    total, helpers, names = classify(d)
    assert total == n
    (d/'symbols.json').write_text(json.dumps(names,indent=2)+'\n')
    result = dict(**{**build,**report},mix=mix,helpers=helpers,trace_sha256=digest(d/'rtl.raw'))
    (d/'verified.json').write_text(json.dumps(result, indent=2)+'\n')
    print('PASS',d,idx,report['cycles'],dict(mix),flush=True)


if __name__ == '__main__':
    for folder in sys.argv[1:]:
        verify(Path(folder).resolve())
