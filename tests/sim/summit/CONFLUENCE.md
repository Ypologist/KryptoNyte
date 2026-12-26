# Confluence • sharing an eight-wide SummitNyte

Run two independent programs on one set of fast execution lanes. Start
with the single-program [Crest8](CREST.md) and [Terrace8](TERRACE.md)
comparison. Keep the ELF and width constant when comparing direct RAM
with cold write-back caches. Then use the same two-context RTL with
one and two runnable harts. A separate metered build retains the old
fixed split and its write-through, set-invalidating hierarchy.

## Hardware boundary

All fast widths below are per physical core. Ports can restrict one
instruction class even when other slots are free.

| Resource | Crest Twin | Confluence |
| --- | --- | --- |
| Issue and commit | Four per hart | Eight total, any split subject to local demand |
| Register names per hart | 128 | 192, including the initial 64 integer and FP names |
| ROB, load and store entries per hart | 64, 32, 16 | 128, 64, 32 |
| Fast arithmetic | Fixed half per hart | Eight shared integer lanes, four M starts including up to two divides, six shared FP pipelines |
| Fast data paths | Two loads and one store per hart | Up to four loads and two stores together |
| Early load safety | Reread at the head | Peer word invalidation and replay, optional head reread |
| Memory | Independently tagged 8-byte sectors and buffered write-through | Direct RAM or one eight-bank Terrace hierarchy with 64-byte lines |

Confluence doubles window storage over Twin. The active scheduler can
choose from a 128-entry history per hart. Vacant history entries never
migrate. Fetch, decode, maps, register storage, control and the precise
execution engines are private. Two primary block streams share a two-block
front end. A spare request can serve a second block for the other hart.
The effective allocation and retirement limits are eight each. Queued
work can cross predicted boundaries. The two private decoders can inspect
more candidates than can enter the windows on one edge.

* `Confluence.scala` instantiates both contexts with the full
  `Summit.terrace8` configuration and **one** `SharedExecution`. Each
  `PackedWindow` offers the oldest eligible local operation at a slot.
  The arbiter alternates preference by slot and by clock. A loser
  remains a candidate. Grants spend the global class credits used to
  filter subsequent offers, including four branch opportunities. Simple
  integer results in the first half can bypass to later slots belonging
  to the same hart. This is a combinational selector with no timing claim.
* Allocation and retirement each use the sibling's prospective prefix.
  Reserve up to four for each when both want four or more. If the peer
  wants two, the local ceiling is six. Backpressure can waste credits
  after this decision. A serial retirement also spends a credit.
  The inactive context stays in reset. Set the population at reset.
* Products (four clocks), divides (variable) and FP results (seven)
  carry an owner in addition to a local ROB name. A correct-path older
  unfinished operation can restart after a local redirect. Fixed-latency
  returns check only that owner's intervening cancellation history.
  A busy divider receives only its owner's kill. FP flags accumulate
  at that hart's retirement. Special operations and exceptions use
  the existing per-hart precise fallback. Protected translation runs
  there. The eight-slot measurements concern ordinary bare RAM.
* Only retiring stores publish. Address and data can become ready
  independently. Unresolved older local stores block the load.
  The youngest covering local store can forward. An incomplete overlap
  waits. A sibling write invalidates completed speculative reads of the
  same aligned eight-byte word for retirement on the next clock. The
  rejection sticks even if the data are restored. Replay uses the
  architectural PC on the precise path. Same-clock peer loads can
  precede a publishing store. When both harts might publish, hold a
  load behind a store in its own prefix to prevent a cyclic order.
  A single serialized bus arbitrates atomics, translation, device
  transactions and fallback memory. A waiting request keeps ownership.
  Peer stores also reach LR/SC reservation checks.
* The [Terrace port model](TERRACE.md) connects eight Verilated Chisel
  slices. All harts on this physical core share one L1 pair, L2 and
  last level. The architectural scoreboard checks hit payloads. The
  independent backing array changes only on a dirty last-level eviction.
  A zero write count at the end of a run can leave dirty data resident.
  There is no implicit cache drain.

This dynamic policy is an educational choice. NVIDIA [documents spatial
partitioning and a transition after a sufficiently long wait for an
interrupt](https://docs.nvidia.com/dccpu/vera-perf-tuning-guide/vera-cpu-and-superchip.html#spatial-multithreading-mode).
Crest Twin has a permanent split. Confluence lends slots each cycle
even when both contexts are active.

## Reproduce the tests

Use the [Summit toolchain](README.md) at the repository root. Set
`OUT` to a new absolute path. Leave `SUMMIT_*` and `TERRACE_*`
experiment overrides unset. Build each top in sequence. The standard
scripts run sbt, Verilator lint, generated assertions and compilation.

```sh
set -eu
v="$PWD/tests/sim/summit"
p="$PWD/rtl/SummitNyte/rv64gc"
mkdir -p "$OUT"
JOBS=2 bash "$v/build-terrace.sh" confluence terrace
JOBS=2 bash "$v/build-spatial.sh" crest-twin-meter
s="$p/build/confluence/terrace/VConfluence"
t="$p/build/crest-twin-meter/VSpatial"
python3 -B "$v/confluence.py" "$s" "$OUT/streams"
python3 -B "$v/meter.py" "$t" "$s" "$OUT/meter"
python3 -B "$v/twin.py" "$OUT/flags" "$s"
python3 -B "$v/revalidate.py" "$t" "$OUT/legacy"
python3 -B "$v/packed.py" --sim "$s" --out "$OUT/packed"
python3 -B "$v/smp.py" --sim "$s" --out "$OUT/order"
python3 -B "$v/litmus.py" "$LITMUS" "$OUT/litmus" "$s"
bash "$v/protection.sh" "$s" "$OUT/pmp"
python3 -B "$v/seip.py" "$s" "$OUT/seip"
python3 -B "$v/guard.py" "$OUT/guard" "$s"
for k in faults stress recurrence interrupt; do
    python3 -B "$v/$k.py" "$OUT/$k" "$s"
done
bash "$v/fma.sh" "$OUT/fma" "$s"
for k in ports subword forward selfmod spill evict2m evict96 chase; do
    python3 -B "$v/terrace.py" --sim "$s" --out "$OUT/banks" --case "$k" --footprint-kib 32
done
python3 -B "$v/regression.py" --pmp --jobs 1 --sim "$s" --out "$OUT/flat" --act "$ACT_FLAT"
SUMMIT_DIRECT=1 python3 -B "$v/sweep.py" "$s" "$ACT_TREE" "$OUT/nested-direct" \
    --limit 25000000 --timeout 3000 -j3 --resume
```

Use one dedicated output directory per simulator, mode and reference
tree. The signature fingerprint does not include environment settings.
The small flat and nested ACT3 fixtures and litmus model are described
in [the test instructions](README.md). The application tests compare
PC, mode, instruction and register writes. The ISA harness compares
signatures. These checks have different coverage.

`confluence.py` checks the two application payloads against the two Spike
streams up to the barrier, including the publishing stores. Scheduling
can change the polling tail, so the code also checks fenced completion
words and hart tags. The lending case reverses the hart on the ALU
stream. The cancellation case puts invalid FP operations and stores
on the wrong path. A second test isolates an illegal instruction.
Race tests check the *observed* early-read, peer-write, retirement order
under delays 0 and 5. A serialized Spike run can choose another legal
interleaving. See `twin.py` for a six-wide FP demand and private flags.

## Same work, one and two active contexts

Use the clean CoreMark revision and port specified in [Crest](CREST.md).
The GCC 14.2 RV64GC LP64D images run 100 iterations, 2,000 bytes,
`-O3 -funroll-loops`. The builder verifies the SHA-256 of each ELF and
executes it on Spike. The five CRC checks per job include final values
`988c` and `844d`. No benchmark sources or binaries are included.

```sh
python3 -B "$v/gu100.py" --source "$CM" --port "$PORT" --out "$OUT/images"
for mode in static direct cached; do
    exe=$s
    if [ "$mode" = static ]; then exe=$t; fi
    for h in 1 2; do
        for image in gzu gzu-validation; do
            (
                if [ "$mode" = direct ]; then export SUMMIT_DIRECT=1; fi
                if [ "$mode" != static ]; then export TERRACE_GU=1; fi
                python3 -B "$v/duet.py" --images "$OUT/images" --case "$image" \
                    --harts "$h" --out "$OUT/$mode-$h-$image" --sim "$exe"
            )
        done
    done
done
```

Each run streams the interleaved retirements to `workloads/streams.cpp`
against independent single-hart Spike jobs. Each job has a private copy
of the data, text and stack in shared RAM. `duet.py` checks the original
text against each relocated copy and allows the separate startup and
post-CRC jump into the rendezvous. The dispatch and rendezvous differ
from the original standalone ELF. Compare the same paired launcher
hash for a fixed input and hart count. Use `roi.txt` for application
events and clocks. Aggregate IPC divides total timed instructions by
the interval from the earliest start to the latest end, inclusive.
The paired speedup over two sequential copies is twice the corresponding
solo clocks divided by that span. These are simulated cycles, with no
measured operating frequency or official benchmark score.

All `rtl.log` counters other than `interval` include setup, speculation
and completion. Counts of issues include retries. `mixedAbove4` counts
clocks when that hart issued five or more and its peer also issued.
`noCommit` bins count idle retirement clocks by the head state in
`PackedWindow.scala`, ordered as inactive, full prefix (zero in this
histogram), empty, long result pending, done but blocked, load, store,
branch and other. Use them as symptoms. They do not assign causal blame.

`demand.h` keys a tag lookup by hart, 40-bit allocation number, local ROB
slot and phase (early load, retirement check, retiring store). Count
the first routed lookup even if the candidate later squashes. A rejected
bank request has yet to look up a tag. A local store-queue bypass uses
no tag. A recheck counts separately. A tag match can still wait for a
port or a prefix. The new `--reread` switch forces rechecks instead of
peer invalidation. The service counter sums inclusive clocks from first
lookup to acceptance for completed demands. Do not divide successful
hit deliveries by deliveries to estimate first-attempt hit rate.

In `meter.py`, two reads, one store and one final read of one word
separated by fences give six successful Twin read deliveries, all hits.
The cold and post-store early attempts missed. The write-back version
has one cold miss and retains the dirty line. Its longer configured
miss delay makes this a useful counting exercise rather than a timing
comparison. The final precise host store is outside these data phases.
