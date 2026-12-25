"""Assemble the pinned ACT3 RV32 F/D corpus for FLEN=64 and obtain Spike signatures."""
from collections import Counter
import concurrent.futures
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys

ENV = Path(__file__).resolve().parents[2]/'riscof/zeronyte/env'
REV = '9bceaf5c02fa1131625bc6228b834e9e884c5801'
ISA = 'rv32ifd_zicsr_zmmul_zicclsm'


def reference(suite, out, source):
    name = '__'.join(source.relative_to(suite).with_suffix('').parts)
    if '#ifdef TEST_CASE_1' not in source.read_text():
        raise ValueError(source)
    folder = out/name
    folder.mkdir(exist_ok=True)
    elf, sig = folder/'test.elf', folder/'reference.signature'
    sig.unlink(missing_ok=True)
    with (folder/'run.log').open('w') as log:
        subprocess.run(['riscv64-unknown-elf-gcc','-march='+ISA,'-mabi=ilp32','-mcmodel=medany',
                        '-static','-nostdlib','-nostartfiles','-g','-T',ENV/'link.ld','-I',ENV,
                        '-I',out/'act-env','-I',suite/'env','-DXLEN=32','-DFLEN=64',
                        '-DTEST_CASE_1',source,'-o',elf],check=True,timeout=120,
                       stdout=log,stderr=subprocess.STDOUT)
        subprocess.run(['spike','-m256','--priv=m','--isa='+ISA,'+signature='+str(sig),
                        '+signature-granularity=1',elf],timeout=60,check=True,
                       stdout=log,stderr=subprocess.STDOUT)
    lines = subprocess.check_output(['riscv64-unknown-elf-nm','-n',elf],text=True).splitlines()
    syms = {x[2]:int(x[0],16) for x in map(str.split,lines) if len(x)==3}
    size = syms['end_signature'] - syms['begin_signature']
    data = bytes.fromhex(sig.read_text())
    if len(data)!=size or not any(data) or not syms['tohost']:
        raise ValueError(f'Incomplete signature for {source}')
    return dict(elf=str(elf), source=str(source), reference_signature=str(sig),
                signature_bytes=size, status='passed')


def generate(root, out):
    suite = root/'riscv-test-suite'
    assert subprocess.check_output(['git','rev-parse','HEAD'],cwd=root,text=True).strip()==REV
    assert not subprocess.check_output(['git','status','--porcelain','--','riscv-test-suite'],
                                       cwd=root,text=True)
    # This version temporarily enables compressed instructions for padding.
    # Preserve the upstream suite and generate a no-C copy of its headers.
    overlay = out/'act-env'
    shutil.copytree(suite/'env',overlay)
    header = overlay/'arch_test.h'
    header.write_text(header.read_text().replace('.option rvc','.option norvc'))
    sources = sorted(s for ext in ['F','D'] for s in (suite/'rv32i_m'/ext/'src').rglob('*.S'))
    assert Counter(s.relative_to(suite).parts[1] for s in sources)=={'F':342,'D':679}
    with concurrent.futures.ThreadPoolExecutor(int(os.getenv('FP_JOBS','4'))) as pool:
        rows = list(pool.map(lambda s:reference(suite,out,s),sources))
    (out/'manifest.jsonl').write_text(''.join(json.dumps(row)+'\n' for row in rows))
    print(len(rows),'Spike reference signatures')


if __name__ == '__main__':
    generate(Path(os.environ['RISCV_ARCH_TEST_ROOT']).resolve(),Path(sys.argv[1]).resolve())
