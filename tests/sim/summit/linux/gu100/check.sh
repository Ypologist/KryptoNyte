#!/usr/bin/env bash
# Verify a completed boot independently of the long-running simulation.
# Run from the same working directory used for run.sh if paths are relative.
set -euo pipefail
name=${1:?usage: check.sh gzu|gzu-validation log-dir [--direct]}
out=${2:?log directory}
case "$name" in
 gzu) retired=34359338; crc='seed=0xe9f5 list=0xe714 matrix=0x1fd7 state=0x8e3a final=0x988c' ;;
 gzu-validation) retired=34352963; crc='seed=0x18f2 list=0xe3c1 matrix=0x0747 state=0x8d84 final=0x844d' ;;
 *) exit 2;;
esac
[[ $(wc -l < "$out/inputs") == 6 ]]
sha256sum --strict -c "$out/inputs"
python3 - "$out" "$retired" "$crc" "${3:-}" <<'PY'
from pathlib import Path
import sys, re
directory, retired, crc, mode = sys.argv[1:]
out = Path(directory)
uart = (out/'uart').read_text()
log = (out/'harts').read_text()
def require(ok, why):
    if not ok:
        raise SystemExit(why)
markers = ('OpenSBI v', 'Linux version ', 'Online CPUs 0-1', 'Pinned CPU0 status 0 CPU1 status 0',
           'Both integer and FP checks passed', 'COREMARK_CRC '+crc, 'COREMARK_PASS',
           'Linux CoreMark exit 0', 'SUMMIT_SHELL_42_OK')
cursor = 0
for marker in markers:
    pos = uart.find(marker, cursor)
    require(pos >= 0, 'missing or out-of-order UART marker '+marker)
    cursor = pos + len(marker)
require('COREMARK_FAIL' not in uart and 'COREMARK_AFFINITY_FAIL' not in uart, 'failed user check')
require(mode in ('', '--direct'), 'invalid memory control')
require(('hierarchy iLookup=' in log) == (mode == ''), 'wrong memory control')
row, = [s for s in log.splitlines() if s.startswith('interval ')]
fields = dict(v.split('=',1) for v in row.split()[1:])
require(fields['start']=='2801712' and fields['stop']=='2801718', 'wrong timer PCs')
require(fields['timed']==retired, 'unexpected U-mode count')
first, last, clocks = (int(fields[k]) for k in ('first','last','clocks'))
require(first>0 and clocks==last-first+1 and clocks>0, 'bad timer interval')
require(abs(int(retired)/clocks-float(fields['ipc']))<5.1e-10, 'bad IPC')
hart = re.search(r'^Boot HART ID\s*:\s*(\d+)', uart, re.M)
require(hart and fields['hart']==hart[1], 'CPU 0 did not run on the boot hart')
for i in (0,1):
    end, = [s for s in log.splitlines() if s.startswith(f'hart={i} ')]
    data = dict(x.split('=',1) for x in end.split())
    require(data['stopped']=='1' and int(data['cycles'])>last and int(data['retired'])>0,
            'incomplete hart')
print(row)
PY
