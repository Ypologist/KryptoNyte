"""Fetch the pinned open Chisel arithmetic dependency into ignored build space."""
import os
from pathlib import Path
import subprocess

REV = '269c45fb57d39e6f9ffa9470b649a4cab978736e'
HERE = Path(__file__).resolve().parent
target = Path(os.environ.get('HARD_FLOAT', HERE / 'target' / 'hardfloat'))
if not target.exists():
    target.parent.mkdir(parents=True, exist_ok=True)
    subprocess.run(['git', 'init', '-q', str(target)], check=True)
    subprocess.run(['git', '-C', str(target), 'fetch', '--depth', '1',
                    'https://github.com/ucb-bar/berkeley-hardfloat.git', REV], check=True)
    subprocess.run(['git', '-C', str(target), 'checkout', '--detach', REV], check=True)
if subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=target, text=True).strip() != REV:
    raise SystemExit('Unexpected HardFloat commit. Set HARD_FLOAT to a clean pinned tree.')
if subprocess.check_output(['git', 'status', '--porcelain', '--', 'hardfloat/src/main'], cwd=target):
    raise SystemExit('HardFloat sources have local changes')
print('Berkeley HardFloat', REV)
