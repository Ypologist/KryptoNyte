"""Count RV64GC shift idioms at sequential edges in a timed Spike stream.

A per-PC visit record is sufficient here. The instruction's immediate
predecessor in a pair must end at that PC. Only the first shift can start
a pair, so these counts cannot overlap. This is an eligibility measurement,
not a scheduler or speed prediction.
"""
from collections import Counter
from pathlib import Path
import csv
import sys


def shift(raw):
    # Return (left?, W?, arithmetic?, dest, source, count) or None.
    q, f, rd = raw & 3, raw >> 13, (raw >> 7) & 31
    n = ((raw >> 7) & 32) | ((raw >> 2) & 31)
    if q == 2 and f == 0 and rd:                    # C.SLLI
        return True, False, False, rd, rd, n
    if q == 1 and f == 4 and ((raw >> 10) & 3) < 2: # C.SRLI or C.SRAI
        rs = 8 + (rd & 7)
        return False, False, bool(raw & 1024), rs, rs, n
    op = raw & 127
    if op not in (19,27):
        return
    word = op == 27
    amt = (raw >> 20) & 63
    funct3 = (raw >> 12) & 7
    top = raw >> 26
    if (word and amt >= 32) or not ((funct3 == 1 and top == 0) or
                                    (funct3 == 5 and top in (0,16))):
        return
    return funct3 == 1, word, top == 16, rd, (raw >> 15) & 31, amt


def require(condition, why):
    if not condition:
        raise ValueError(why)


def profile(source, total):
    with source.open() as file:
        rows = list(csv.DictReader(file))
    stream = {int(r['pc'],16): r for r in rows}
    require(len(rows) == len(stream), 'duplicate PC')
    require(sum(int(r['visits']) for r in rows) == total, 'timer count')
    hist = Counter()
    for pc, row in stream.items():
        seq = int(row['sequential'])
        require(0 <= seq <= int(row['visits']), 'sequential count')
        if not seq:
            continue
        b = shift(int(row['encoding'],16))
        if b is None or b[0]:
            continue
        candidates = []
        for width in (2,4):
            if pc-width in stream:
                insn = int(stream[pc-width]['encoding'],16)
                if (insn & 3 == 3) == (width == 4):
                    candidates.append(insn)
        # The two linked GU images have no overlapping instructions.
        require(len(candidates) == 1, 'ambiguous sequential predecessor')
        a = shift(candidates[0])
        if a is None or not a[0] or a[1] != b[1] or not a[3] or a[3] != b[4] or not b[3]:
            continue
        hist['adjacent'] += seq
        width = (32 if a[1] else 64) - a[5]
        scale = a[5] - b[5]
        if width not in ((8,16) if a[1] else (8,16,32)) or not 0 <= scale <= 3:
            continue
        hist['sites'] += 1
        hist['eligible'] += seq
        hist['scaled' if scale else 'plain'] += seq
        hist['signed' if b[2] else 'unsigned'] += seq
        hist['same' if a[3] == b[3] else 'distinct'] += seq
        hist['word' if b[1] else 'xlen'] += seq
    return hist


if __name__ == '__main__':
    base = Path(sys.argv[1])
    keys = 'adjacent sites eligible plain scaled signed unsigned same distinct word xlen'.split()
    writer = csv.writer(sys.stdout,lineterminator='\n')
    writer.writerow(['image','retired',*keys])
    for key,n in [('gzu',34359338),('gzu-validation',34352963)]:
        h = profile(base/(key+'.csv'),n)
        writer.writerow([key,n,*[h[k] for k in keys]])
