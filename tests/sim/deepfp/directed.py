"""Check FP bypass, speculative recovery and precise traps on the real ELF adapter."""
import os
from pathlib import Path
import re
import subprocess
import sys

HERE = Path(__file__).resolve().parent
SIM = HERE.parent/'build/deepfp_sim'
LINK = HERE.parents[1]/'riscof/zeronyte/env/link.ld'
ISA = 'rv32ifd_zicsr_zmmul'
HEADER = '''
.option norvc
.section .text.init,"ax"
.global rvtest_entry_point
rvtest_entry_point:
    la t0,begin_signature
    li t1,0x55
    sw t1,0(t0)
'''
ENABLE = '''
    li t2,0x2000
    csrs mstatus,t2
    li t2,0x3f800000
    fmv.w.x f1,t2
'''
FOOTER = '''
    la t2,tohost
    li t3,1
    sw t3,0(t2)
1:  j 1b
.section .tohost,"aw"
.balign 8
.global tohost,fromhost
tohost: .dword 0
fromhost: .dword 0
.section .data,"aw"
.balign 8
.global begin_signature,end_signature
begin_signature: .zero 32
end_signature:
'''
CHAIN = r'''
    # Eight independent results, then consume the last one at first valid.
    .irp reg,2,3,4,5,6,7,8,9
    fmul.s f\reg,f1,f1
    .endr
    fadd.s f9,f9,f1
    fmadd.s f9,f9,f9,f9
    fcvt.w.s t2,f9
    addi t2,t2,1
    sw t2,4(t0)
    # A younger integer load may not skip an intervening FP store.
    sw t2,8(t0)
    fsw f9,8(t0)
    lw t3,8(t0)
    sw t3,12(t0)
    # WAW, WAR and a wrong path with a pending exceptional arithmetic op.
    fadd.s f4,f1,f1
    fsub.s f5,f4,f1
    fadd.s f4,f4,f4
    li t3,0x7f800001
    fmv.w.x f6,t3
    beq t2,t2,2f
    fadd.s f4,f6,f6
    fsw f4,0(t0)
    fsflagsi 31
2:  fsw f4,16(t0)
    fsw f5,20(t0)
    frflags t2
    sw t2,24(t0)
    fclass.s t2,f4
    sw t2,28(t0)
'''


def build(out, name, text):
    src = out/(name+'.S')
    src.write_text(text)
    elf = src.with_suffix('.elf')
    subprocess.run(['riscv64-unknown-elf-gcc','-march='+ISA,'-mabi=ilp32d','-nostdlib',
                    '-mno-relax','-T',LINK,src,'-o',elf],check=True)
    return elf


def check(elf, expected):
    reference = elf.with_suffix('.spike')
    subprocess.run(['spike','--isa='+ISA,'+signature='+str(reference),
                    '+signature-granularity=4',elf],timeout=10,check=True)
    assert reference.read_text().split()==expected, (elf,reference.read_text())
    for wait in (0,1,6,19):
        sig = elf.with_suffix(f'.{wait}.sig')
        output = subprocess.check_output([SIM,'--elf',elf,'--signature',sig,'--wait-cycles',str(wait)],
                                         text=True,timeout=10)
        assert sig.read_bytes()==reference.read_bytes()
        if elf.stem=='chain':
            stats = dict(re.findall(r'(\w+)=(\d+)',output))
            assert int(stats['peakConsecutive'])>=8 and int(stats['fpBypass'])>=2,output
            assert int(stats['fpCancel'])>0,output
        print('PASS',elf.name,wait,output.strip())


def trap(out, name, instruction, cause=2, address=None, prefix=ENABLE, fcsr=0):
    elf = build(out,name,HEADER+prefix+'\nfault:\n    '+instruction+
                '\n    fsw f1,4(t0)\n    sw t1,8(t0)\n    fsflagsi 31\n'+FOOTER)
    symbols = subprocess.check_output(['riscv64-unknown-elf-nm',elf],text=True)
    pc = int(re.search(r'^(\w+) \w fault$',symbols,re.M)[1],16)
    text = subprocess.check_output(['riscv64-unknown-elf-objdump','-d',elf],text=True)
    word = int(re.search(rf'^{pc:x}:\s+(\w+)',text,re.M)[1],16)
    val = word if address is None else address
    for wait in (0,6):
        env = os.environ.copy()
        if cause in (5,7):
            env['DEEP_FP_ERROR'] = hex(address)
        sig = elf.with_suffix(f'.{wait}.sig')
        trace = sig.with_suffix('.trace')
        p = subprocess.run([SIM,'--elf',elf,'--signature',sig,'--trace',trace,'--wait-cycles',str(wait)],
                           capture_output=True,text=True,timeout=10,env=env)
        expected = f'fcsr={fcsr} fpWrites={int(bool(prefix))} trap cause={cause} pc={pc:x} tval={val:x}'
        assert p.returncode==2 and expected in p.stderr,(name,expected,p.stderr)
        assert [int(x,16) for x in sig.read_text().split()]==[0x55]+[0]*7
        assert all(int(x.split()[2],16)<pc for x in trace.read_text().splitlines()[1:])
    print('PASS',name,expected)


def main(out):
    out.mkdir(exist_ok=True,parents=True)
    check(build(out,'directed',(HERE/'fp_directed.S').read_text()),
          (HERE/'fp_directed.expected.txt').read_text().split())
    check(build(out,'chain',HEADER+ENABLE+CHAIN+FOOTER),
          ['00000055','00000007','40c00000','40c00000','40800000','3f800000','00000000','00000040'])
    trap(out,'disabled','fadd.s f3,f1,f1',prefix='')
    trap(out,'bad_frm','fadd.s f3,f1,f1,dyn',prefix=ENABLE+'    fsrmi 5\n',fcsr=160)
    for name, word in [('sqrt_s_rs2',0x581081d3),('sqrt_d_rs2',0x5a1081d3),
                       ('rm5',0x0010d1d3),('rm6',0x0010e1d3),('half',0x041081d3),
                       ('move_d_x',0xf20081d3),('move_x_d',0xe20081d3),
                       ('cvt_l_s',0xc02081d3),('cvt_s_l',0xd02081d3),
                       ('unknown_csr',0x7ff021f3),('reserved_fld',0x00029187)]:
        trap(out,name,f'.word 0x{word:08x}')
    for name,op,cause,offset in [('fld-align','fld',4,4),('fsd-align','fsd',6,4),
                                 ('flw-align','flw',4,2),('fsw-align','fsw',6,2),
                                 ('fld-error','fld',5,8),('fsd-error','fsd',7,8)]:
        trap(out,name,f'{op} f1,{offset}(t0)',cause,0x80002000+offset)


if __name__ == '__main__':
    main(Path(sys.argv[1]).resolve())
