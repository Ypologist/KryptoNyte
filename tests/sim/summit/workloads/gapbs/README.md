# A serial graph traversal on SummitNyte

The build includes the original DOBFS routine from the
[Graph Algorithm Platform Benchmark Suite](https://github.com/sbeamer/gapbs/tree/941462c7c42e786e4e006a9211b0576ef78d23f7).
Scott Beamer and contributors provide the upstream algorithm, graph
structures and BFS verifier. Keep their checkout and LICENSE.txt together.
This directory contains the experiment driver, graph generator, small
guest runtime and checkers. There is no bundled benchmark distribution.

We use an undirected connected graph. A cycle visits all vertices and
a 32-bit linear congruential generator seeded with 47 adds three possible
neighbors per vertex. Remove self edges and duplicates. Sort each
neighborhood. Both binaries use this identical CSR representation, source
zero, serial execution, the upstream switching thresholds and no logging.
The native driver calls BFSVerifier. The guest requires the complete
native parent vector. A separate Python check rebuilds both graph files
twice, derives the distances with a queue, verifies each parent edge and
rejects a known bad parent. The upstream command-line driver also runs
with -s -r 0 -n 1 -v. Only the two controlled drivers require identical
parent selection. Different valid BFS trees can describe the same distances.

## Local prerequisites

In addition to the Summit build tools, supply a clean local GAPBS checkout
at the linked revision and a RISC-V Linux header tree. No download is
performed. The reference build used Clang and LLD 21.1.8 targeting
RV64GC / LP64D with -O3 and link-time optimization, plus the following
cross headers under a single include directory.

* libstdc++-15-dev-riscv64-cross 15.2.0-16ubuntu1cross1
* libc6-dev-riscv64-cross 2.43-2ubuntu2cross1
* linux-libc-dev-riscv64-cross 7.0.0-13.13cross1

The header tree supplies C++ declarations. The guest is freestanding and
links neither a Linux runtime nor libstdc++. It uses one bounded array
allocator, no reclamation during the job, and a zero wall-clock stub for
the unused host timing facilities. The host tools are GCC, Python 3,
RISC-V binutils and Spike. The measured quantity is retired instructions
per simulated clock. The exercise produces no official GAPBS score.

## Run from the repository root

Build Reach8 and Reach10 as described in REACH.md, then Brook10 as in
BROOK.md. Set GAPBS, RV64_LINUX_INCLUDE and a fresh OUT. The include
directory contains c++/15, stdio.h and the target headers. Store artifacts
outside the source tree. Each size needs its own output directory.

~~~sh
d=tests/sim/summit/workloads/gapbs
b=rtl/SummitNyte/rv64gc/build
bash "$d/prepare.sh" "$GAPBS" "$RV64_LINUX_INCLUDE" 256 "$OUT"
bash "$d/measure.sh" "$OUT" "$b/reach8/terrace/VConfluence" \
  "$b/reach10/terrace/VConfluence" "$b/brook10/terrace-metered/VConfluence"
~~~

The second command validates saved successful jobs before resuming.
A partial log must be retained separately before a retry. The checksums
are intended for one's own trusted local build products. The script
executes native programs in OUT. Inputs of 256 and 2048 vertices were
measured. The generator also supports 8192 for further experiments.

## Interpret the receipts

Compare all six executions against their Spike stream. Hash every trace
record after removing only the clock column. The first kernel instruction
at bfs_begin is included. Stop immediately before bfs_end and count the
inclusive clock span from the first to the last retained instruction.
Retirement groups may straddle either boundary. The wrapper initializes
the graph and checks the parent vector outside this interval. It can
affect the cache state. Hint counters cover the entire guest. A useful
hint was filled before the first admitted L1D tag access to the line.
The demand can be speculative. A late request can still overlap part of
a miss. Neither category measures cycles saved.

| Vertices | Edges | Kernel instructions | Reach8 | Reach10 | Off | Stride | Indexed | Both |
| ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| 256 | 999 | 26,690 | 8,280 | 7,944 | 7,944 | 7,948 | 7,944 | 7,948 |
| 2,048 | 8,172 | 267,162 | 72,543 | 68,316 | 68,316 | 68,213 | 68,316 | 68,223 |

The six rightmost columns are traversal clocks. Whole-job counts are
available in results.csv. For 256 vertices stride prefetch reduced
whole-job clocks from 25,808 to 25,726 even though traversal cost four
more clocks. The gain in the larger case is 103 traversal clocks.
The indexed policy alone allocated no new lines on either graph.
