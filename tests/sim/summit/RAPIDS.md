# Rapids10 integer execution

Start from [Basin10](BASIN.md) with its 160-entry ring and separate
architectural maps per hart. Both configurations retain ten decode
and retirement positions. Rapids10 has two product starts. Rapids10x4
is an explicit four-product alternative. Both have two iterative
dividers. A divider launch reserves the corresponding start position
for that edge. These limits are shared across harts.

[Rapids.scala](../../../rtl/SummitNyte/rv64gc/src/main/scala/scabook/riscv/Rapids.scala)
registers four unsigned 32 by 32 partial products and a correction for
each signed operand. The following edge combines them and selects
the low or high half. MULW sign-extends its 32-bit result.
Confluence.scala delivers one tagged result per product pipe.
A consumer can see the low result on the second edge. The high
result goes through writeback. Suppress a killed context's preview
and completion without disturbing the other hart.

Divide and remainder first take magnitudes, then skip zero high groups
and process four dividend bits per step. Restore the sign and width.
A zero divisor and signed overflow produce the architectural results.
The implementation accepts another divide on the same lane only
after the current operation has finished or been killed.

## Checks

Use the [normal prerequisites and RV64 image builder](README.md#matched-rv64-workloads).
Point WORK to the directories containing coremark and fir with their
Spike references. Choose a fresh OUT, unset simulator overrides and
run at the repository root.

~~~sh
set -e
v=tests/sim/summit
b=rtl/SummitNyte/rv64gc/build
JOBS=1 bash "$v/check-rapids.sh"
for c in rapids10 rapids10x4; do
    JOBS=1 bash "$v/build-terrace.sh" "$c" terrace-metered
    s="$b/$c/terrace-metered/VConfluence"
    SUMMIT_GROVE=2 SUMMIT_LATE=1 python3 -B "$v/rapids.py" "$s" "$OUT/$c-arithmetic"
    SUMMIT_GROVE=2 SUMMIT_LATE=1 python3 -B "$v/rates.py" "$OUT/$c-rates" "$s" --shoal
done
python3 -B "$v/rapids_short.py" "$b/rapids10/terrace-metered/VConfluence" \
    "$b/rapids10x4/terrace-metered/VConfluence" "$WORK" "$OUT/short"
~~~

Append --check to the last command to reconstruct short.csv from
the logs, fixed image digests, pass markers and recorded settings.
Keep the original simulator paths.

The isolated divider tests completed 34,331 cases with 19 cancellations
for each design. The old launch spacing was 33 clocks for word and 65
for full width. The new ranges were 5 to 12 and 5 to 20 respectively.
The product tests launched 31,976 each. At four registered edges 1,309
were canceled before completion. At two edges only 436 were still in
flight at a kill. Each surviving result and tag was checked.

In the integrated arithmetic guest both configurations match 1,810
Spike retirements. The direct runs take 930 and 929 clocks and the
cached runs with wait five both take 5,891. The independent groups
each have four products. Their final retirements are separated by
two clocks with two starts and one with four. In a dependent chain
both designs show two clocks for MUL and MULW, three for high halves.
The small operands in the divide chain give five clocks. Use the
unit test for the range. Group retirement gaps alone do not measure
the delay through a physical arithmetic path.

## Cold whole programs

The first pair holds Grove at 2 with Fold and Weave off. The second
uses Grove 1, Fold 3 and Weave 1. Each pair holds late accumulation
on, Relay, Tide and Brook off, and the live, unfinished, control,
load and store budgets at 160, 160, 160, 96 and 64. Each configuration
runs a separate cold simulation with the same input, startup and exit.

| Settings | Program | Retired | Two starts | Four starts |
| --- | --- | ---: | ---: | ---: |
| First | CoreMark | 405,020 | 90,879 | 90,806 |
| First | FIR | 36,696 | 17,219 | 16,469 |
| Second | CoreMark | 405,020 | 85,375 | 85,381 |
| Second | FIR | 36,696 | 17,216 | 16,466 |

The last two columns are clocks. FIR checks all 1,024 outputs.
The one-iteration CoreMark functional run includes initialization.
Its small change even reverses sign. It cannot stand in for a
100-iteration timed region. Neither simulation establishes a
physical frequency or the cost of two extra product lanes.
