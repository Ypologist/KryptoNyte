# Count capacity, offers and accepted work

This is a host-side observer and a set of RV64GC guests. It adds no
execution hardware to [Cove10](COVE.md). Use the same ten-wide machine
for each run. The questions concern the unit of measurement and
whether the interfaces can sustain a burst of useful work.

## Run

```sh
bash tests/sim/summit/build-terrace.sh cove10 terrace-metered
sim=$PWD/rtl/SummitNyte/rv64gc/build/cove10/terrace-metered/VConfluence
out=$(mktemp -d)
python3 -B tests/sim/summit/census.py "$sim" "$out/ports"
python3 -B tests/sim/summit/census.py "$sim" "$out/ports" --check
```

The output directory for the first run must be new. The second invocation
recompiles each input and compares its bytes, rereads the Spike and RTL
architectural streams through each hart's barrier, verifies publication
and successful exit, then checks every sampled clock and the summary.
The profiles use the live successor, Grove’s TAGE control, ready move copies
and selected constants completed at rename, no Relay value prediction,
Weave enabled, neither Tide nor Brook and late floating-point addends.
See the actual option assignments in `census.py`. Use `--case loop --harts 2`
for just the two-context loop. The full experiment has seven guests,
one or two active contexts, and three memory conditions.

## What a clock means

* The optional `--grant-log FILE` output is a CSV with one row per
  simulated clock. Columns h0 and h1 count issues from each hart.
  At most ten issue positions are available to the pair. The branch,
  complex integer (including divide) and FP masks are subsets. Do not
  add them to h0 and h1. A granted operation can be squashed or replayed.
* readOffer and writeOffer precede readiness. A hit in the store queue
  can supply a result without a data-port transfer. Columns read and
  write count successful packed transfers after readiness, excluding
  bus errors and serial requests. A transfer is neither a line fill
  nor a backing write. The measurement boundary is the connection
  between the generated packed core and the Terrace harness. It does
  not prove a fully integrated multiport SRAM at a physical clock.
* Retired counts architectural records including both harts, so a
  fused pair can retire twice. The issue and retirement histograms are
  checked separately against the event stream. The intervals up to
  the publishing barrier are fixed. The subsequent polling loop can
  execute a different number of times on a different schedule.

## Results

For the compact cached loop, each body contains four aligned loads and
two stores to separate words 72 bytes apart. Eight groups repeat twelve
times. The harts use different pages. The same payload can make different
demands on the ports after a miss or when the peer is active.

| Active | Mode | Clocks | Four plus two offered | Four plus two accepted | Longest uninterrupted run |
|---:|---|---:|---:|---:|---:|
| 1 | Direct | 143 | 95 | 95 | 95 |
| 1 | Cached | 598 | 93 | 71 | 64 |
| 1 | Cached, added wait 5 | 1,506 | 400 | 0 | 0 |
| 2 | Cached | 837 | 275 | 120 | 79 |

The two-context run sees both harts issue on 358 clocks. A separate
one-context unrolled guest with the same word separation accepts all
six on 68 cached clocks. With 64-byte separation, all the addresses
select the same word bank and the count is zero. The two whole guests
also differ in line footprint. These counts isolate a simultaneous
transfer condition, not the cost of bank conflicts in isolation.

The single-hart direct arithmetic test reaches ten issues on 312 of
361 clocks and ten retirements on 321. Its body combines eight additions
with two multiplies. A separate sequence of 384 independent conditional
branches fills four branch slots on 96 edges. A jump-heavy guest reports
two predicted taken transfers on 245 clocks. These experiments answer
different questions. No guest sustains all advertised peaks together.
