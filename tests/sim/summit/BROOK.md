# Brook10 and two kinds of cache hint

Brook adds a switch at the L1 data cache to [Tide10](TIDE.md).
The default leaves both predictors off. The earlier software-free
Terrace prefetch experiment has its own control. Keep it off here.
These experiments require the cache path.

* `SUMMIT_BROOK=1` learns an address difference for a load PC.
* `SUMMIT_BROOK=2` learns B[A[i]]. A producer returns the index.
  Subtract that index times the consumer's element size from the
  consumer address at retirement. A repeated base, scale and pair
  of PCs train the rule. A new response can then supply the index
  for a hint before the corresponding consumer issues.
* `SUMMIT_BROOK=3` enables both. The indexed candidate takes priority.

[Brook.scala](../../../rtl/SummitNyte/rv64gc/src/main/scala/scabook/riscv/Brook.scala)
holds two 64-entry, PC-indexed tables per hart. Full PC comparisons
reject index collisions. Two-bit confidence must saturate. There is
one training port per table and one response selection per hart.
The stride entry samples the oldest eligible retiring load. The
index rule samples adjacent eligible retiring loads, preferring a
pair across groups. Index values must fit unsigned 24 bits. This is
a prediction about addresses. The learner has no dependency oracle.

Only a valid kept load response can trigger a hint. A hint may still
come from speculation. The target must be in the RAM aperture, off
the source line and off the entire device line. It must be on the
current stride page or the previously observed consumer page. A hint
cannot request translation, produce a register value, validate a load
or authorize a store. Tests exercise the bare RAM path. There is no
claim of timing side-channel isolation.

## Reproduce

Start in the repository root with the [normal tools](README.md),
a fresh OUT directory and no simulator overrides.

~~~sh
v=tests/sim/summit
JOBS=1 bash "$v/build-terrace.sh" brook10 terrace-metered
s=rtl/SummitNyte/rv64gc/build/brook10/terrace-metered/VConfluence
python3 -B "$v/brook.py" "$s" "$OUT/tests"
python3 -B "$v/brook_guard.py" "$s" "$OUT/guard" >"$OUT/guard.log"
~~~

The directed guests compare the full Spike stream. They use five
backing wait cycles, the local predictor and no separate Tide,
Weave, Relay or Fold optimization. Counts below are whole programs.

| Guest | Retired | Off | Stride | Indexed | Both |
| --- | ---: | ---: | ---: | ---: | ---: |
| 128-byte stride | 30,882 | 44,273 | 44,141 | 44,273 | 44,141 |
| Shuffled gather | 98,470 | 66,797 | 65,704 | 65,711 | 65,711 |
| Short masked index | 4,653 | 3,866 | 3,905 | 4,027 | 3,897 |

See [the GAPBS lab](workloads/gapbs/README.md) for a source-pinned
application and kernel-only clocks. Its configuration differs from the
three directed probes. Check both denominators.

## Reading the attribution

The simulator observes the RTL cache and hints. Each offered hint
finds a busy port, hits a line or allocates a request. The first
admitted demand can arrive before a fill completes (late) or after
it completes (useful). That demand can itself be speculative.
Stores, unused evictions and outstanding requests have separate bins.
In the shuffled gather, all 35 indexed allocations were late. The
1,086-clock reduction is compatible with partially overlapped misses.
The counters cannot assign those clocks to individual hints.

Each guard test runs at waits zero and five. Moving a device word
eight bytes inside a predicted line suppresses one of 15 offers.
A squashed stream with 20 returned loads has zero retired loads and
zero offers. These fixtures test eligibility and training, not a
general claim that speculation cannot affect cache state.
