"""Extract matched physical stage metrics from one or more route directories."""
import csv
import re
import sys
from pathlib import Path


def collect(folder):
    log = (folder / 'route.log').read_text()
    if 'GLOBAL done' not in log and 'EXTRACTED done' not in log:
        raise ValueError(f'Incomplete implementation in {folder}')
    if not re.search(r'^Total\s+\d+\s+\d+\s+[\d.]+%\s+0\s+/\s+0\s+/\s+0\s*$', log, re.M):
        raise ValueError(f'Check global routing overflow in {folder}')
    for stage in ('placed', 'cts', 'global', 'extracted'):
        if stage == 'extracted' and 'EXTRACTED done' not in log:
            continue
        part = log.split('STAGE ' + stage + '\n')[1].split('tns max ', 1)
        area = int(re.search(r'Design area (\d+) um\^2', part[0])[1])
        setup, hold = map(float, re.findall(r'worst slack (?:max|min) ([-\d.]+)', part[0]))
        tns = float(part[1].split()[0])
        drv = (folder / f'{stage}.drv').read_text().count('(VIOLATED)')
        paths = {}
        for key in ('max', 'min', 'r2r'):
            s = (folder / f'{stage}.{key}').read_text()
            paths[key] = float(re.search(r'([-\d.]+)\s+slack \(', s)[1])
            if key == 'r2r':
                start, end = re.findall(r'^(?:Startpoint|Endpoint): (\S+)', s, re.M)
            if stage != 'placed' and 'clock network delay (propagated)' not in s:
                raise ValueError(f'Check clock propagation in {folder}/{stage}.{key}')
        if abs(paths['max'] - setup) > 0.01 or abs(paths['min'] - hold) > 0.01:
            raise ValueError(f'Path and slack disagree at {folder}/{stage}')
        yield dict(name=folder.name, stage=stage, area_um2=area, setup_ps=setup,
                   hold_ps=hold, tns_ps=tns, violations=drv,
                   r2r_ps=round(1000 - paths['r2r'], 3),
                   all_ps=round(1000 - setup, 3), launch=start, capture=end)


if __name__ == '__main__':
    rows = [row for arg in sys.argv[1:] for row in collect(Path(arg))]
    out = csv.DictWriter(sys.stdout, fieldnames=list(rows[0]))
    out.writeheader()
    out.writerows(rows)
