# Delta10 and shared binary16 execution

Start from [Horizon10 with fallback](BYPASS.md). Keep its live route
and both descriptor settings, the four-start Rapids integer control,
Basin's per-hart window, renaming and memory credits, the six shared
floating-point positions and the independent late-addend switch.

In `rtl/SummitNyte/rv64gc/src/main/scala/scabook/riscv/`, Delta.scala
handles the half arithmetic decode, scalar boxing, active elements
and merge. Inlet.scala and Confluence.scala reserve by operation
class and destination clock. A scalar binary16 operand must have
48 high ones, otherwise arithmetic consumes a canonical quiet NaN.
The same check applies to a late scalar addend. The eight packed
elements have no box. An unmasked e16,m1 operation can write eight
active results but takes one position and retires once. Preserve the
old value of inactive elements. A long vector calculation uses a
pair of long paths for four successive starts. A 13-clock return
can also be a scalar double, so latency alone cannot select the unit.
Use the original live tag and flush checks before writeback.

This is selected standard Zfh/Zvfh arithmetic and element memory
support. Keep the extension advertisement conservative. There is no
claim of full V, masks or all Zfh instructions. The ISA reference for
these guests is Spike with `rv64gcv_zfh_zvfh`. See the
[unprivileged ISA](https://docs.riscv.org/reference/isa/v20260120/unpriv/unpriv-index.html).
The design borrows budgets from
[DP-12531-001 v0.7, section 3.9](https://docs.nvidia.com/olympus-cpu-core-software-optimization-guide-dp12531-001v0-7.pdf#page=19).
It implements RISC-V semantics.

## Reproduce from the repository root

Follow [the build prerequisites](README.md), including HardFloat.
Use a new output directory for each run.

```sh
bash tests/sim/summit/build-terrace.sh delta10 terrace-metered
sim=$PWD/rtl/SummitNyte/rv64gc/build/delta10/terrace-metered/VConfluence
out=$(mktemp -d)
for mode in 0 1
do
    SUMMIT_LATE=$mode python3 -B tests/sim/summit/delta.py "$sim" "$out/half-$mode"
done
SUMMIT_LATE=1 python3 -B tests/sim/summit/inlet.py "$sim" "$out/inlet"
SUMMIT_LATE=1 python3 -B tests/sim/summit/estuary.py "$sim" "$out/late"
for d in 0 5
do
    SUMMIT_LATE=1 python3 -B tests/sim/summit/peer_fp.py "$sim" "$out/peer-$d" --wait "$d" --late
done
```

Each Delta guest runs on direct RAM with zero wait and on Terrace
with five added wait clocks. Compare the architectural records and
128-bit results to Spike. Include exception causes and partial
element transfers in the restart checks. Unit of work is the same
ELF with late acceptance off and on.

| Guest | Retirements | Vector results | Direct clocks off / on | Cached clocks off / on |
|---|---:|---:|---:|---:|
| delta | 435 | 20 | 648 / 648 | 2,356 / 2,356 |
| delta-round | 3,393 | 720 | 19,667 / 19,667 | 48,372 / 48,372 |
| delta-restart | 115 | 2 | 273 / 273 | 1,453 / 1,453 |
| delta-rates | 1,467 | 708 | 3,133 / 3,009 | 6,532 / 6,367 |

The five rounding settings, 16 inputs and 15 operations give 1,200
read-and-clear observations of fflags per round run. The restart test
takes causes 5 and 7 at addresses 0x80040018 and 0x80040028 after four
elements. The handler checks vstart. On retry, the prefix survives.

For direct memory, measure the inclusive retirement span in each
labelled interval. The 96-operation rotating scalar and packed
add, multiply and FMA intervals each take 16 clocks. Divide and
square root take 48 scalar or 381 packed clocks. In the dependent
32-operation scalar chains, the gaps are 2, 3, 4, 6 and 6 clocks.
The corresponding packed gaps are 2, 3, 4, 13 and 13. Late capture
reduces each FMA gap to 2. The two chains each remove 31 waits of
two clocks, explaining all 124 direct clocks saved. Cache timing
changes the whole-program difference to 165. The previous peer
test compares 2,052 and 2,049 retirements to independent references
at both delays. No physical frequency is inferred.
