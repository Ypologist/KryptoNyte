# Horizon10 with live fallback

[Horizon10](HORIZON.md) made an empty route queue block fetch. The
second experiment adds SUMMIT_AHEAD=2. Keep the live lookup (0)
and mandatory queue (1) for comparison.

When the active hart has no descriptor, permit the independent
live successor to serve the accepted packet. Train on that packet.
Suppress enqueue for the same start PC. When a descriptor exists,
keep the original consumption, end check and discard rules. The
counter called bubbles measures observations of an empty queue,
including times the live path made progress. Count the fallback
services separately. Each hart owns its cursor, table and queue.

Run the [regular build and tools](README.md) from a clean environment.
Use the original matched RV64 image tree WORK, including references,
and a new directory OUT.

~~~sh
set -e
v=tests/sim/summit
JOBS=1 bash "$v/build-terrace.sh" horizon10 terrace-metered
s=rtl/SummitNyte/rv64gc/build/horizon10/terrace-metered/VConfluence
python3 -B "$v/horizon.py" "$s" "$OUT/directed"
python3 -B "$v/horizon_sweep.py" "$s" "$WORK" "$OUT/apps"
SUMMIT_AHEAD=2 SUMMIT_GROVE=2 SUMMIT_LATE=1 python3 -B "$v/atlas.py" "$s" "$OUT/maps"
SUMMIT_AHEAD=2 SUMMIT_GROVE=2 SUMMIT_LATE=1 python3 -B "$v/rapids.py" "$s" "$OUT/arithmetic"
~~~

Repeat the sweep with --check to reconstruct routes.csv from the six
sets of logs. The matched execution includes the complete cold guest.
The application table records clocks in the three modes.

| Program | Retired | Live | Mandatory | Fallback | Queued / live services in mode 2 |
| --- | ---: | ---: | ---: | ---: | ---: |
| CoreMark, one iteration | 405,020 | 85,381 | 96,014 | 85,381 | 2,144 / 68,041 |
| FIR | 36,696 | 16,466 | 16,597 | 16,466 | 369 / 4,282 |

The mode 0 and 1 receipts agree with the original Horizon results
after removing the added zero fallback field. For each of these
two guests, mode 2 reproduces every logged line of mode 0 except
the route statistics. The optional queue neither saves clocks on
these inputs nor proves a shorter path in silicon. Leave the default
at mode 0.
