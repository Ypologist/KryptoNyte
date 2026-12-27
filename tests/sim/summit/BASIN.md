# Basin10 and admission credits

Basin10 inherits [Estuary10](ESTUARY.md). Each of the two contexts has
a physical ring of 160 slots. Wrap at 160 even though the index is
eight bits. Each context maps 96 initial architectural names across
integer, FP and vector state and starts with 160 free names. One
rotating tag accompanies each live slot. This is a linked scaling
decision. No independent physical register area is inferred from a
software limit.

[Basin.scala](../../../rtl/SummitNyte/rv64gc/src/main/scala/scabook/riscv/Basin.scala)
defines the interface. PackedWindow.scala takes the smaller of live
and unfinished credits when admitting a prefix. It checks branch,
load and store quotas including older admissions on the same edge.
A waiting operation can need replay. Charge it against the unfinished
limit while its request is outstanding. Measure occupancy before the
edge on both contexts. A full observation can overlap another limit
or occur with no eligible younger operation.

| Environment variable | Maximum per context | Counts |
| --- | ---: | --- |
| SUMMIT_WINDOW | 160 | Live instructions |
| SUMMIT_RESERVE | 160 | Pending or waiting instructions |
| SUMMIT_BRANCHES | 160 | Live control transfers, including resolved |
| SUMMIT_LOADS | 96 | Live loads |
| SUMMIT_STORES | 64 | Allocated store queue entries |

## Reproduce

Use a new OUT directory and [the normal tools and matched RV64 workload
builder](README.md#matched-rv64-workloads). Set WORK to its result tree
containing coremark and fir, including fresh Spike ref files. With no
environment overrides, run from the repository root.

~~~sh
set -e
v=tests/sim/summit
for c in estuary10 basin10; do
    JOBS=1 bash "$v/build-terrace.sh" "$c" terrace-metered
done
b=rtl/SummitNyte/rv64gc/build
s="$b/basin10/terrace-metered/VConfluence"
python3 -B "$v/basin.py" "$s" "$OUT/pressure"
python3 -B "$v/basin_sweep.py" "$b/estuary10/terrace-metered/VConfluence" \
    "$s" "$WORK" "$OUT/cohort"
~~~

The pressure test uses 1,180 payload retirements per hart. It checks
the barrier interval against Spike, including delayed branches and
wrong-path stores. Seventeen jobs include two harts, waits of zero
or five and a 73/21/5/9/7 unequal budget. Each individual limit is
driven to its cap in the corresponding directed test.

The sweep checks each ELF digest, Spike retirement stream, exit
and meter ranges before writing capacity.csv. Append --check to
rebuild the CSV from the logs without invoking the simulator. Reuse the
same simulator paths for that check. The 28 cold jobs hold Grove at 2
and late accumulation at 1. Relay, Fold, Weave, Tide and Brook stay off.
CoreMark executes one functional iteration. FIR checks 1,024 outputs.
These clocks include startup and exit.

| Live / unfinished / control | Loads / stores | CoreMark clocks | FIR clocks |
| --- | --- | ---: | ---: |
| Estuary 128 / 128 / 128 | 64 / 32 | 92,242 | 16,491 |
| 64 / 64 / 64 | 32 / 16 | 98,934 | 16,864 |
| 128 / 128 / 128 | 64 / 32 | 92,242 | 16,491 |
| 160 / 160 / 160 | 64 / 32 | 91,454 | 16,447 |
| 160 / 160 / 160 | 96 / 64 | 91,375 | 16,447 |
| 160 / 80 / 160 | 96 / 64 | 91,685 | 16,533 |
| 160 / 160 / 64 | 96 / 64 | 91,292 | 16,447 |

The full grid includes both load limits at both store limits for
each large window. Reducing live control credits to 64 saved 83
clocks on this short CoreMark image, while 32 cost 122 clocks
compared with 160. No inference about an undisclosed commercial
queue size or physical frequency follows from this control.
