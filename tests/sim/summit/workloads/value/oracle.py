"""Check the host answer against a second implementation on the saved edge list."""
from pathlib import Path
import heapq
import re
from struct import pack, unpack
import sys


def fp(x):
    return unpack("<f", pack("<f", x))[0]


def pagerank(rows):
    n = len(rows)
    damp = fp(0.85)
    base = fp((1.0-damp) / n)
    score = [fp(1/n)] * n
    for step in range(20):
        change = 0
        for i, neighbors in enumerate(rows):
            total = 0
            for j in neighbors:
                total = fp(total + fp(score[j] / len(rows[j])))
            new = fp(base + fp(total * damp))
            change += abs(fp(new - score[i]))
            score[i] = new
        if change < 1e-4:
            break
    print("PageRank sweeps", step+1)
    return [unpack("<I", pack("<f", val))[0] for val in score]


def paths(rows):
    best = [2**31] * len(rows)
    best[0] = 0
    queue = [(0, 0)]
    while queue:
        cost, vertex = heapq.heappop(queue)
        if cost != best[vertex]:
            continue
        for other in rows[vertex]:
            a, b = sorted((vertex, other))
            trial = cost + 1 + (53*a + 97*b) % 31
            if trial < best[other]:
                best[other] = trial
                heapq.heappush(queue, (trial, other))
    return best


def verify(method, folder):
    n, m, arcs, lo, hi = map(int, (folder / "shape").read_text().split())
    rows = [[] for _ in range(n)]
    for line in (folder / "graph.el").read_text().splitlines():
        a, b = map(int, line.split())
        if not 0 <= a < b < n:
            raise ValueError("edge order or range")
        rows[a].append(b)
        rows[b].append(a)
    if not (2*m == arcs == sum(map(len, rows)) and
            min(map(len, rows)) == lo and max(map(len, rows)) == hi and
            all(r == sorted(set(r)) and r for r in rows)):
        raise ValueError("CSR shape")
    answer = list(map(int, re.findall(r"(\d+)u,", (folder / "answer.inc").read_text())))
    if answer != {"PR": pagerank, "SSSP": paths}[method](rows):
        raise ValueError("incorrect native answer")
    print(method, n, m, "all outputs verified")


if __name__ == "__main__":
    verify(sys.argv[1], Path(sys.argv[2]))
