# Cairn10 and competing predictor updates

Cairn10 is a controlled change to [Fjord10](FJORD.md). Keep the same
ten-wide shared core, per-hart histories and storage, direction tables
and cache interface. Each hart can send **one** retiring conditional to
its tagged trainer per clock. Set the two options before reset.

| SUMMIT_GROVE | SUMMIT_PREFER_ERROR=0 (default) | SUMMIT_PREFER_ERROR=1 |
|---|---|---|
| 0, local | First conditional | First conditional |
| 1, TAGE | First conditional | First missed direction if any, else first conditional |
| 2, TAGE-SC | First conditional | First missed direction if any, else first conditional |

No retiring conditional means no writer. A miss means the selected
direction disagreed with the resolved direction. A target error by
itself does not qualify. A younger branch that resolved on a discarded
path must never claim this port.

## Implementation

In `PackedWindow.scala` the eligibility mask is the intersection of
actual retirement and conditional branch slots. Priority is in
architectural age order relative to the current head, even across wrap.
The original grant uses committed history at the start of the clock.
A promoted writer needs its own saved prefix. If two older conditionals
retire with it, both of their resolved directions belong in its prefix.
No outcome of the writer or of a younger conditional belongs there.

Assertions compare every snapshot, including the chosen prefix, with
an independent step through the retiring outcomes. Committed history
still advances through all of them. `PackedSupply.scala` passes the
selected PC, prefix and outcome to `Grove.update`. The latter reads
current table contents. A grant need not install a tag, and a mistake
made at fetch need not persist when reread. Local training, target
selection, branch recovery, precise exceptions and the memory paths
are unchanged. This policy adds selection logic and no second trainer.
Physical timing is a separate question.

## Exercise both harts

Use the [lab setup](README.md) in a clean shell. Run from the root.

~~~bash
set -eu
v=tests/sim/summit
JOBS=1 bash "$v/build-terrace.sh" cairn10 terrace-metered
s=rtl/SummitNyte/rv64gc/build/cairn10/terrace-metered/VConfluence
out=$(mktemp -d)
export SUMMIT_LATE=1 SUMMIT_WEAVE=1 SUMMIT_FOLD=3 SUMMIT_GROVE=1
export SUMMIT_AHEAD=0 SUMMIT_RELAY=0 SUMMIT_TIDE=0 SUMMIT_BROOK=0
export SUMMIT_PREFER_ERROR=1
python3 -B "$v/cairn.py" "$s" "$out/writer"
python3 -B "$v/grove.py" "$s" "$out/history" --relay 0 --fold 3
python3 -B "$v/horizon.py" "$s" "$out/routes"
~~~

`cairn.py` sets both options for each of twelve jobs. A divide lets
multiple branches wait together. Check both harts' retirement intervals
against Spike up to the barrier and check the publication words and
exit. A wrong-path store would damage a guard word. The illegal encoding
following it must not trap. The local runs must agree cycle for cycle
with the option off and on.

The simulator checks the selected one-hot position on every edge.
Its `cairn` line counts all clocks with a retiring conditional (`edges`),
the subset with several (`multi`), and those with at least one error
(`missEdges`). `firstWrong` counts errors in the oldest conditional.
`selectedWrong` counts errors in selected writers. `changed` counts a
grant to a later conditional. Each row must satisfy
`selectedWrong = firstWrong + changed`. With priority active in modes
1 and 2 it must also satisfy `selectedWrong = missEdges`. These counts
span the whole guest. A clock with several missed directions contributes
only once to `missEdges`.

In the delayed cached TAGE test, hart 0 saw 75 clocks with one retiring
conditional, 171 with two and 25 with three under the original policy.
That gives 492 branches over 271 training clocks. A miss was present on
15 of them and the first branch was wrong on two. With priority on,
there were 11 error clocks in a new execution, nine with a later grant.
The new trajectory prevents subtracting these counts as though both
policies had seen identical groups.

The cold one-pass CoreMark control retires 405,020 instructions. Its
TAGE runs take 85,375 and 78,996 clocks in option order. TAGE-SC
takes 89,190 and 78,875. The short FIR retires 36,696 instructions
in 17,216 clocks for all four choices. These are complete functional
images. Use the separate 100-iteration driver for timed experiments.
