"""Replay compiled F/D signatures and the unchanged Flow32 RV32I + Zmmul gate."""
import concurrent.futures
import json
import os
from pathlib import Path
import subprocess
import sys

SIM = Path(__file__).resolve().parents[1]
ROOT = SIM.parents[1]
CPU = SIM/'build/deepfp_sim'


def replay(job):
    elf, reference, output, delay, is_fp = job
    output.mkdir(parents=True, exist_ok=True)
    stem = output/f'wait{delay}'
    sig = stem.with_suffix('.sig')
    trace = stem.with_suffix('.trace')
    args = [CPU,'--elf',elf,'--signature',sig,'--wait-cycles',str(delay),'--max-cycles','4000000']
    env = os.environ.copy()
    if is_fp:
        env['DEEP_FP_BYTE_WINDOW'] = '1'
    else:
        args.extend(['--trace',trace])
    try:
        run = subprocess.run(args,env=env,check=True,stdout=subprocess.PIPE,stderr=subprocess.STDOUT,
                             timeout=180,text=True)
        stem.with_suffix('.log').write_text(run.stdout)
        if is_fp:
            actual = b''.join(int(w,16).to_bytes(4,'little') for w in sig.read_text().split())
            expected = bytes.fromhex(reference.read_text())
            if not expected or actual != expected:
                i = next((i for i,(a,b) in enumerate(zip(actual,expected)) if a!=b), min(len(actual),len(expected)))
                raise ValueError(f'mismatch at byte {i}: {actual[i:i+8].hex()} vs {expected[i:i+8].hex()}')
        else:
            assert sig.read_bytes()==reference.read_bytes(), 'signature'
            subprocess.run([sys.executable,ROOT/'tests/riscof/issue_trace.py',trace,
                            reference.parent/'spike.log',elf],check=True,stdout=subprocess.PIPE,
                           stderr=subprocess.STDOUT,text=True)
        return 'PASS', str(stem)
    except (ValueError,AssertionError,subprocess.SubprocessError) as e:
        return 'FAIL', str(stem), str(getattr(e,'stdout',None) or e)


def run(cases, out, workers):
    assert len({row[0] for row in cases})==len(cases)
    jobs = [(elf,ref,out/name,delay,fp) for name,elf,ref,fp in cases for delay in [0,6]]
    with concurrent.futures.ThreadPoolExecutor(workers) as pool:
        results = list(pool.map(replay,jobs))
    for item in results:
        print(*item,flush=True)
    failures = sum(r[0]!='PASS' for r in results)
    print(f'{len(cases)} images at two wait settings, {failures} failures')
    if failures or not cases:
        raise SystemExit(1)


if __name__ == '__main__':
    root, out = map(Path,sys.argv[1:3])
    if root.is_file():
        rows = [json.loads(line) for line in root.read_text().splitlines()]
        assert len(rows)==1021 and len({r['source'] for r in rows})==1021
        assert all(r['status']=='passed' for r in rows)
        cases = [(Path(r['elf']).parent.name,Path(r['elf']),Path(r['reference_signature']),True)
                 for r in rows]
    else:
        cases = [('__'.join(elf.parents[1].relative_to(root).parts),elf,elf.parents[1]/'ref/Reference-Spike.signature',False)
                 for elf in sorted(root.rglob('dut/test.elf'))]
        assert len(cases)==44
    run(cases,out,int(os.environ.get('FP_JOBS',4)))
