"""Generate scalar F/D operations, expected results and flags from Spike."""
from argparse import ArgumentParser
from pathlib import Path
import random
import re
import subprocess as sp

MASK64 = (1 << 64) - 1
RM = (("rne", 0), ("rtz", 1), ("rdn", 2), ("rup", 3), ("rmm", 4))
FMT = {"s": 0, "d": 1}
REG_A, REG_B, REG_C, REG_D = 3, 4, 5, 6
FMA = {"fmadd", "fmsub", "fnmadd", "fnmsub"}


def enc(op, fmt, rm):
    """RISC-V FP encoding, with f3/f4/f5/f6 fixed in the generated code."""
    code = {"fadd": (0x00, 0x53), "fsub": (0x04, 0x53),
            "fmul": (0x08, 0x53), "fdiv": (0x0c, 0x53),
            "fsqrt": (0x2c, 0x53)}
    if op in code:
        funct7, opcode = code[op]
        funct7 += FMT[fmt]
        return (funct7 << 25) | ((REG_B if op != "fsqrt" else 0) << 20) | (REG_A << 15) | (rm << 12) | (REG_D << 7) | opcode
    _, opcode = {"fmadd": (0, 0x43), "fmsub": (0, 0x47),
                      "fnmsub": (0, 0x4b), "fnmadd": (0, 0x4f)}[op]
    return (REG_C << 27) | (FMT[fmt] << 25) | (REG_B << 20) | (REG_A << 15) | (rm << 12) | (REG_D << 7) | opcode


def f32_box(bits):
    return (0xffffffff00000000 | bits) & MASK64


def values(fmt):
    if fmt == "s":
        raw = [0x00000000, 0x80000000, 0x3f800000, 0xbf800000,
               0x40000000, 0x40400000, 0x00800000, 0x00000001,
               0x7f7fffff, 0x7f800000, 0xff800000, 0x7fc00000,
               0x7f800001, 0xffc00042, 0x3f000000, 0x33800000]
        return [f32_box(x) for x in raw]
    return [0x0000000000000000, 0x8000000000000000, 0x3ff0000000000000,
            0xbff0000000000000, 0x4000000000000000, 0x4008000000000000,
            0x0010000000000000, 0x0000000000000001, 0x7fefffffffffffff,
            0x7ff0000000000000, 0xfff0000000000000, 0x7ff8000000000000,
            0x7ff0000000000001, 0xfff8000000000042, 0x3fe0000000000000,
            0x3ca0000000000000]


def make_cases():
    rng = random.Random(0x5a17c0de)
    all_cases = []
    for fmt in ("s", "d"):
        vals = values(fmt)
        # Add selected malformed single-precision boxes to verify invalid input handling.
        malformed = [0x000000003f800000, 0x123456787fc00000] if fmt == "s" else []
        for op in ("fadd", "fsub", "fmul", "fdiv", "fsqrt", "fmadd", "fmsub", "fnmadd", "fnmsub"):
            for rm_name, rm in RM:
                items = []
                if op == "fsqrt":
                    items.extend((a, 0, 0) for a in vals + malformed)
                else:
                    # Directed cross products emphasize zero, signs, extrema and NaNs.
                    pairs = [(vals[i], vals[j]) for i, j in
                             ((2, 2), (2, 3), (3, 3), (2, 0), (8, 7), (7, 8), (7, 4), (9, 9), (0, 0), (0, 2), (4, 5),
                              (6, 7), (8, 4), (9, 2), (10, 2), (11, 2), (12, 2),
                              (13, 2), (14, 15), (15, 14))]
                    if op in ("fmadd", "fmsub", "fnmadd", "fnmsub"):
                        for i, (a, b) in enumerate(pairs):
                            items.append((a, b, vals[(i * 5 + 2) % len(vals)]))
                        items.extend((a, b, c) for a, b, c in
                                     ((vals[2], vals[2], vals[3]), (vals[8], vals[2], vals[8]),
                                      (vals[9], vals[0], vals[10]), (vals[11], vals[2], vals[13])))
                    else:
                        items.extend((a, b, 0) for a, b in pairs)
                    for _ in range(45):
                        a, b = rng.choice(vals), rng.choice(vals)
                        c = rng.choice(vals) if op in FMA else 0
                        items.append((a, b, c))
                    if fmt == "s":
                        items.extend((bad, vals[2], vals[0]) for bad in malformed)
                # Broad mantissa/exponent coverage beyond the special cases.
                def random_value():
                    return f32_box(rng.getrandbits(32)) if fmt=='s' else rng.getrandbits(64)
                for _ in range(80):
                    items.append((random_value(), random_value() if op!='fsqrt' else 0,
                                  random_value() if op in FMA else 0))
                for a, b, c in items:
                    all_cases.append((op, fmt, rm_name, rm, a, b, c))
    return all_cases


def reference(out, cases):
    # Keep the straight-line program, operands and tohost in disjoint ranges.
    linker = out/'layout.ld'
    linker.write_text("""OUTPUT_ARCH(riscv)
ENTRY(_start)
SECTIONS {
  .text 0x80000000 : { *(.text.init) *(.text) }
  .rodata 0x80200000 : { *(.rodata) }
  .tohost 0x80400000 : { *(.tohost) }
}
""")
    asm = ['.option norvc', '.option norelax', '.section .text.init,"ax"',
           '.global _start,tohost,fromhost', '_start:', 'li t0,0x6000',
           'csrs mstatus,t0', 'la s0,operands']
    data = ['.section .rodata,"a"', '.balign 8', 'operands:']
    for op,fmt,mode,_,a,b,c in cases:
        data.append(f'.dword 0x{a:016x},0x{b:016x},0x{c:016x}')
        # Move all 64 bits, including malformed single-precision boxes.
        for k in range(3):
            asm.extend([f'ld t0,{8*k}(s0)',f'fmv.d.x f{3+k},t0'])
        operands = 'f3' if op=='fsqrt' else 'f3,f4,f5' if op in FMA else 'f3,f4'
        asm.extend(['addi s0,s0,24','csrw fflags,zero',f'{op}.{fmt} f6,{operands},{mode}',
                    'fmv.x.d a0,f6','csrr a1,fflags'])
    asm.extend(['li t0,1','la t1,tohost','sd t0,0(t1)','1: j 1b',
                '.section .tohost,"aw"','.balign 8','tohost: .dword 0','fromhost: .dword 0'])
    source, obj, elf, log = [out/f'ops.{suffix}' for suffix in ('S','o','elf','log')]
    source.write_text('\n'.join(asm+data)+'\n')
    sp.run(['clang','--target=riscv64-unknown-elf','-march=rv64gc','-mabi=lp64d',
            '-c',source,'-o',obj],check=True,timeout=90)
    sp.run(['ld.lld','-T',linker,obj,'-o',elf],check=True,timeout=30)
    sp.run(['spike','-m256','--isa=rv64gc','--priv=msu','--log-commits',f'--log={log}',elf],
           check=True,timeout=20)
    # Verify the actual instruction, three input words, result copied
    # through FMV.X.D, and the flags read by CSRRS on the next edge.
    rows = []
    reg = re.compile(r'\b([xf])\s*(\d+)\s+0x([a-f0-9]+)')
    insn = re.compile(r'\(0x([a-f0-9]{8})\)')
    sources = [None]*3
    state = 'op'
    with log.open() as stream:
        for line in stream:
            m = insn.search(line)
            if not m:
                continue
            word = int(m[1],16)
            dest = reg.search(line,m.end())
            if not dest:
                continue
            kind,n,v = dest[1],int(dest[2]),int(dest[3],16)
            if kind=='f' and 3<=n<=5:
                sources[n-3] = v
            if kind=='f' and n==6:
                op,fmt,_,rm,a,b,c = cases[len(rows)]
                if state!='op' or word!=enc(op,fmt,rm) or [a,b,c]!=sources:
                    raise ValueError(f'input mismatch at {len(rows)} {word:08x} {sources}')
                expected,opcode,state = v,word,'result'
            elif state=='result' and kind=='x' and n==10:
                if expected!=v:
                    raise ValueError('FMV.X.D result differs from f6')
                state = 'flags'
            elif state=='flags' and kind=='x' and n==11:
                if v>31:
                    raise ValueError('invalid flags')
                rows.append(f'{opcode:08x} {a:016x} {b:016x} {c:016x} {expected:016x} {v:02x}')
                state = 'op'
                sources = [None]*3
    if len(rows)!=len(cases) or state!='op':
        raise ValueError(f'only {len(rows)} of {len(cases)} complete')
    (out/'ops.txt').write_text('\n'.join(rows)+'\n')
    print(f'{len(rows)} scalar F/D words verified against Spike')


if __name__=='__main__':
    p = ArgumentParser()
    p.add_argument('out',type=Path)
    directory = p.parse_args().out
    directory.mkdir(parents=True,exist_ok=True)
    reference(directory,make_cases())
