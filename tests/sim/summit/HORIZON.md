# Horizon10 and queued fetch hints

Horizon10 adds an optional ahead stage to the four-start
[Rapids10x4 control](RAPIDS.md). The first comparison uses the live
lookup (SUMMIT_AHEAD=0) and a mandatory queued route (1). Leave the
live path enabled by default.

Each hart has a separate 512-entry tagged table indexed by an XOR
of two address slices. An independent cursor predicts a start PC,
a second fetch address and a successor. A miss tries the following
64-byte sector. The four-entry descriptor queue contains virtual
addresses only. It cannot train direction history, change a return
stack or authorize a memory access. The actual fetch still checks
translation, execute permissions and instruction boundaries.

PackedSupply.scala checks a descriptor against the current fetch PC.
The first accepted sector supplies a training event. Compare its
live predicted successor with the queued end PC. On a disagreement
discard the remaining descriptors and restart. A context clear also
purges stale entries. Normal branch resolution remains necessary.
An end correction is a front-end event, distinct from a mispredicted
architectural branch. A table tag hit does not validate the successor.

### Reproduction

Use [the Summit tools](README.md) with a new OUT directory.

~~~sh
set -e
v=tests/sim/summit
JOBS=1 bash "$v/build-terrace.sh" horizon10 terrace-metered
s=rtl/SummitNyte/rv64gc/build/horizon10/terrace-metered/VConfluence
python3 -B "$v/horizon.py" "$s" "$OUT/routes"
SUMMIT_AHEAD=1 SUMMIT_GROVE=2 SUMMIT_LATE=1 python3 -B "$v/atlas.py" "$s" "$OUT/protection"
SUMMIT_AHEAD=1 SUMMIT_GROVE=2 SUMMIT_LATE=1 python3 -B "$v/rapids.py" "$s" "$OUT/arithmetic"
~~~

The directed tests cover compressed turns, an alternating indirect
target, a pressured window and a faulting hart beside a working peer.
Compare per-hart payloads against Spike, guard words after squashes,
and the identity enqueued = accepted + dropped + left in the queue.
Run both direct and cached memory.

For the cold application comparison take the second pair of
[RAPIDS.md](RAPIDS.md), preserving all 12 controls, and add only
SUMMIT_AHEAD at 0 and 1. Use the same WORK and two independent
whole guests with the matching Spike reference.

~~~sh
for p in fir coremark; do
  for a in 0 1; do
    SUMMIT_AHEAD=$a SUMMIT_GROVE=1 SUMMIT_RELAY=0 SUMMIT_FOLD=3 \
    SUMMIT_WEAVE=1 SUMMIT_TIDE=0 SUMMIT_BROOK=0 SUMMIT_LATE=1 \
    SUMMIT_WINDOW=160 SUMMIT_RESERVE=160 SUMMIT_BRANCHES=160 \
    SUMMIT_LOADS=96 SUMMIT_STORES=64 \
    "$s" --elf "$WORK/$p/code.elf" --spike "$WORK/$p/ref" --cycles 5000000 \
      >"$OUT/$p-$a.log" 2>&1
  done
done
~~~

| Cold guest | Retired | Live clocks | Queued clocks | Tag hits / accepted | End corrections |
| --- | ---: | ---: | ---: | ---: | ---: |
| CoreMark, one iteration | 405,020 | 85,381 | 96,014 | 52,378 / 53,465 | 24,684 |
| FIR, 1,024 outputs | 36,696 | 16,466 | 16,597 | 3,343 / 3,427 | 1,630 |

CoreMark enqueued 57,903 descriptors. It accepted 53,465, discarded
4,438 and ended empty. Active clocks without window supply increased
from 7,847 to 20,998. The count of empty-queue observations overlaps
other stalls. Do not charge every observation as an extra cycle.
There is no timing estimate from this experiment.
