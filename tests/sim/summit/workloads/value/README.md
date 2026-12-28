# When can a load repeat its last value?

This is a controlled experiment on [Cairn10](../../CAIRN.md).
Use the ten-wide metered Terrace simulator, one active hart and one
fresh process per condition. Keep the existing two-context implementation.
The only difference within a pair is `SUMMIT_RELAY=0` or `1`. Both
settings disable memory renaming. The same physical predictor tables
are present even when the guesses are disabled. No RTL changes or
special instructions are required.

## Inputs

Use the tools from the [Summit lab](../../README.md) and the
[GAPBS header setup](../gapbs/README.md). The drivers require Python
3.10+, GNU coreutils, a little-endian host with IEEE binary32 and binary64,
Spike, RISC-V binutils, Clang/LLD 21 and a native GNU C/C++ compiler.
Use separate local source directories. Upstream sources, benchmark
executables and reference data stay outside Git.

* [GAPBS](https://github.com/sbeamer/gapbs/tree/941462c7c42e786e4e006a9211b0576ef78d23f7)
  by Scott Beamer and contributors, under the upstream BSD license.
  Use the same connected graph as the existing BFS lab. Invoke the upstream
  serial `DOBFS`, `PageRankPullGS` and `DeltaStep` routines without changing
  their bodies. PageRank uses tolerance 0.0001 and a limit of 20 sweeps.
  Shortest paths start at vertex zero with a bin width of 8. An undirected
  edge (a,b), a < b, weighs 1 + ((53a + 97b) mod 31). Each host verifier
  runs first. The guest must match every answer, including the bits of each
  rank. `oracle.py` independently traverses the saved edge list.
  The freestanding runtime supplies bounded storage for one job. Threads,
  exceptions, logging and I/O are disabled on the guest.
* [NPB 3.0 OpenMP C, CG](https://github.com/benchmark-subsetting/NPB3.0-omp-C/tree/5d565d916cad47bf09a2fa7432bf8e5fa95446ec)
  credits Yarrow, Kuszmaul, Satoh and Conti. See the permission notice
  at the top of CG/cg.c. The serial host saves the inputs and answer to
  the second rolled sparse product in the first conjugate-gradient call.
  The initial search direction is constant. This second direction varies.
  The 1,400-row host run must pass full Class S verification. A separate
  128-row diagnostic uses the same generator parameters, with no class
  designation. Check every row independently in Python. On the guest
  execute just the original rolled product once and compare all answer
  bits. No guest solver or class score is implied.
* A synthetic chain of 8,192 dependent hops uses eight static pointer
  loads and eight payload loads per loop. Every visited payload contributes
  to a checked sum. Change only the contents of a fixed-size array between
  an eight-node ring and a permutation of 256 nodes. A permutation is
  deterministic but defeats simple last-value reuse at these PCs.

## Run

Provide absolute paths to clean upstream checkouts `GAPBS` and `NPB`, the
cross-header tree `RV64_LINUX_INCLUDE` and a fresh output root `OUT`. Use
a filesystem with space for raw Spike and retirement logs. Run from the
repository root. Start with the two ring cases before proceeding to the
larger ones.

~~~bash
set -eu
v=tests/sim/summit
d="$v/workloads/value"
JOBS=1 bash "$v/build-terrace.sh" cairn10 terrace-metered
sim="$PWD/rtl/SummitNyte/rv64gc/build/cairn10/terrace-metered/VConfluence"
python3 -B -m unittest discover -v -s "$d"
mkdir -p "$OUT/inputs" "$OUT/results"
pair() {
    python3 -B "$d/measure.py" "$OUT/inputs/$1" "$OUT/results/$1" \
        --sim "$sim" >"$OUT/$1.csv"
    python3 -B "$d/measure.py" "$OUT/inputs/$1" "$OUT/results/$1" \
        --check >"$OUT/$1.checked"
    cmp "$OUT/$1.csv" "$OUT/$1.checked"
}
for n in 8 256; do
    bash "$d/build-chase.sh" "$n" "$OUT/inputs/ring-$n"
    pair "ring-$n"
done
cmp "$OUT/inputs/ring-8/text.bin" "$OUT/inputs/ring-256/text.bin"
for n in 256 2048; do
    bash "$v/workloads/gapbs/prepare.sh" "$GAPBS" "$RV64_LINUX_INCLUDE" \
        "$n" "$OUT/inputs/bfs-$n"
    pair "bfs-$n"
    for op in PR SSSP; do
        bash "$d/build-graph.sh" "$GAPBS" "$RV64_LINUX_INCLUDE" \
            "$op" "$n" "$OUT/inputs/$op-$n"
        cmp "$OUT/inputs/bfs-$n/graph.inc" "$OUT/inputs/$op-$n/graph.inc"
        pair "$op-$n"
    done
done
for n in 128 1400; do
    bash "$d/build-cg.sh" "$NPB" "$n" "$OUT/inputs/cg-$n"
    pair "cg-$n"
done
~~~

`measure.py --check` rereads the two receipts without running RTL.
Its program key comes from the image directory name. The executable
hash can depend on the build path. Compare it within a pair. The ELF,
Spike reference and complete retirement stream excluding cycle numbers
must also be identical. The raw trace hash includes all timestamps.
Use separate run directories if the simulator or any input changes.

## Reading a row

The whole program starts with cold caches. The timed part starts at the
first retirement at `roi_begin` and ends immediately before `roi_end`
(`bfs_begin` and `bfs_end` in the original BFS lab). Both endpoint
**clocks** are counted, even if part of a retirement group straddles
the boundary. Setup may already have warmed the cache. Whole and inner
instruction counts include real control flow, with no synthetic repeat
multipliers. All cache, predictor, issue, redirect and idle counters cover
the complete simulation. The graphs, chain, and sparse product are
separate tests and have no common benchmark score.

In [Relay](../../RELAY.md), `vp = okV + wrongV + discarded`. The first
two terms are the checked attempts. Only `okV` reaches retirement with
a verified guess. Divide it by all retired nonzero-destination integer
loads for architectural coverage. The consumer count includes repeated
and squashed grants. Some predictions never reach verification. A
counter for a cache retry is separate from a rejected value. The nine
zero-retirement states must partition the no-retire clocks exactly.
A head-state label alone cannot tell how many cycles changing a component
would save. See [the counter definitions](../../CONFLUENCE.md).

The clock and physical design are unchanged within each comparison.
At a common period the elapsed-time ratio is the cycles ratio.
No measured whole-core period is assumed.
