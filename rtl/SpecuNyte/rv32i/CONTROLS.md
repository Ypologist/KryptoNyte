# SpecuNyte issue and recovery experiments

Why can a two-wide processor retire fewer than one instruction per cycle?
Two possible causes here are a busy issue bank beside an idle bank and a
resolved branch waiting behind an older operation. Test each change on its
own, then enable both. The default [SpecuNyte](README.md) stays banked
with retirement-time redirects.

| Build | `Window` switches | Selection | Redirect |
|---|---|---|---|
| `specu` | defaults | oldest ready per bank | commit |
| `unified` | `unified = true` | two oldest ready globally | commit |
| `early` | `early = true` | oldest ready per bank | execute |
| `combined` | both | two oldest ready globally | execute |

All four have one RV32I thread, two integer units, two-wide front end and
retirement, eight two-slot ROB rows, 48 physical registers and a single
ordered data port. They use the same 64 weakly not-taken two-bit counters,
direct JAL and sequential JALR predictions, commit-only training, wakeup
latency and row restrictions. The switches apply to two-wide windows only.

## Follow a pair through the machine

**Selection.** Interleave both ready masks in (row, lane) order, starting at
the circular ROB head. Remove the first grant before selecting the second.
Either port can read either bank. Each grant carries its original slot
through writeback, including the store dependency tag used for forwarding.
Two results can write distinct rows of one completion bank in the same
cycle. Retirement still reads the original row in lane order.

**Recovery.** Execute orders new misses and detected exceptions by distance
from the head. A known older exception blocks a younger redirect. A
retiring fault has priority. An older branch that resolves later can
replace a younger correction. On repair, suppress new grants and dispatch,
discard the front end and cut the ROB immediately after the winning branch.
Preserve older reads, execution, writeback and any retiring prefix. Restore
the branch's preceding store and resume fetching at the corrected PC.

At dispatch the speculative map already includes the packet. Save that
map per row. For a lane-zero redirect, undo the lane-one writer using its
previous physical name. This also preserves a JALR link overwritten by
the killed instruction. Rebuild ownership from the committed names after
this cycle's retirement plus **all** surviving uncommitted destinations.
This includes earlier writers hidden by a later write to the same register.
Clear killed busy bits and honor surviving wakeups. Restoring an old free
bitmap verbatim would lose names freed since dispatch.

External accesses still require the in-order head. A store changes memory
only on a successful transfer. A forwarded load uses the nearest older
store under the [scratchpad contract](README.md#ordered-scratchpad).
There is no speculative device access, rollback of external writes or
out-of-order fault delivery.

### Measured trace with memory waits

In `target/<build>/control.6.exec`, PCs below are hex offsets from
0x80000000. The two ready operations at 20 and 28 originally occupied
lane zero in different rows. A later branch at 58 is followed by another
taken branch at 68. All three builds retire the same 36 instructions.

| Build | Grant 20 | Grant 28 | First redirect | Retire 58 | Retire 64, 68 | Retire 70 |
|---|---:|---:|---:|---:|---:|---:|
| unified | 25 | 25 | 73 | 73 | 82 | 91 |
| early | 25 | 26 | 71 | 73 | 80 | 87 |
| combined | 25 | 25 | 71 | 73 | 80 | 87 |

The first correction moves forward two cycles. The next retirement
moves from cycle 82 to cycle 80. Both intervals exclude the retiring
branch and the next retirement, giving eight and six empty cycles.
A stalled older instruction can hide more of the refill.

## Reproduce

Use the [RV32I study prerequisites and inputs](../../DuoIssueNyte/rv32i/STUDY.md),
including the completed width-study manifest, reference streams and `BOOK`. The original baseline is the preserved
run from [#58](https://github.com/Ypologist/KryptoNyte/tree/9c51016e4d010c0374fcd05278c86ec09d9d7b3a)
with the original banked issue and commit-time redirect.
Use [74a3aac](https://github.com/Ypologist/KryptoNyte/tree/74a3aaccd4db9da61ab30cc6514da0b3c00b136e)
for all three controls. Run from the KryptoNyte root.

```sh
set -eu
for name in unified early combined
do
  tests/sim/check_window.sh "$name"
  JOBS=4 python3 tests/sim/issue_study/window.py "$name"
done
```

Each gate passed its sbt suite, generation, Verilator lint, all 40 RV32I
ELFs against Spike at immediate response and all 40 with variable waits.
Five directed ELFs passed at both latencies. Directed tests include
simultaneous wakeup, same-bank priority, WAW and physical name reuse,
two wrong predictions in one cycle, a delayed older redirect, faults
before or concurrent with a correction, forwarding and wrong-path stores.
The architectural runs check signatures and retirement traces. This is
coverage for the stated environment, without a certification claim.

## Measurements

Each run used the same RV32I Dhrystone, CoreMark, FIR plus dot product and
19 Embench-IoT images with software multiplication and immediate byte-window
memory. All 236,802,283 retirements per build matched the per-image counts,
results and seven-word retirement digests of the one-wide reference. IPC
is the geometric mean of 22 image IPCs. Percentages of cycles pool the raw
counters over all images. These events can overlap.

| Build | Cycles | IPC | CPI | Change in IPC | ROB full | Bank contention | Two grants from one bank |
|---|---:|---:|---:|---:|---:|---:|---:|
| specu | 412,683,230 | 0.5951 | 1.6803 | baseline | 31.75% | 22.27% | 0.00% |
| unified | 403,473,905 | 0.6045 | 1.6543 | +1.57% | 30.26% | 18.01% | 7.54% |
| early | 374,720,062 | 0.6469 | 1.5458 | +8.70% | 28.65% | 22.94% | 0.00% |
| combined | 365,525,529 | 0.6586 | 1.5183 | +10.67% | 26.64% | 18.75% | 7.79% |

Bank contention means at least two ready in one original bank. It remains
observable with global selection. It counts neither lost grants nor
cycles saved. On 8.56% of cycles in `early` there were at least two ready
in one bank and none in the other outside a flush. This leaves an idle
port. That distribution occurred on 2.68% and 2.67% of all cycles in
`unified` and `combined`. Both ports issued on every such opportunity.
The original baseline did not record this narrower event. Its one-grant
per bank rule makes dual grants from one bank impossible. More than two
ready instructions competed for two slots on 15.71%, 16.15% and 16.40%
of cycles in `unified`, `early` and `combined`, respectively.

| Build | Redirects | Retired prediction misses | Empty cycles | Mean gap (cycles) |
|---|---:|---:|---:|---:|
| specu | 15,053,569 | 15,053,569 | 120,428,552 | 8.00 |
| unified | 15,053,569 | 15,053,569 | 120,428,552 | 8.00 |
| early | 15,627,789 | 15,135,727 | 82,757,316 | 5.47 |
| combined | 15,670,613 | 15,187,203 | 82,763,259 | 5.45 |

Count each gap from a retiring miss to the next retirement, excluding
both endpoints. A speculative redirect can later be squashed or still
be in flight at the stop. It contributes to the redirect count but only
a retired miss starts a gap. The same predictor can make different
predictions because changing fetch timing changes which committed
updates it has seen. The gap also includes any other overlapping stalls.

Global selection alone improved IPC on 20 images, tied on `nsichneu`
and increased `slre` from 4,707,085 to 4,713,523 cycles. Both execute-time
variants improved all 22. Adding global selection to early recovery
increased geometric mean IPC by 1.81%. Adding early recovery to global
selection increased it by 8.96%. Of 37,963,168 fewer cycles with `early`,
37,671,236 are accounted for by shorter total empty intervals. These
counts describe the trace, without isolating every cause of a stall.

## Timing and area

Use the [matched ASAP7 baselines](../../../physical_design/asap7/RESULTS.md)
and the [balanced recovery experiment](../../../physical_design/asap7/BALANCE.md)
for physical comparisons. The latter preserves the combined cycle counts
while moving part of the recovery work into register read.

## Historical Nangate45 diagnostic

The archived 45 nm numbers below used the [earlier mapper](https://github.com/Ypologist/KryptoNyte/tree/cdb023a582c52edf470fd624a53d2b08c81e7dce/tests/sim/issue_study)
and a different load and clock. They are excluded from the ASAP7 comparison.

| ABC flow | Build | Cells | Area (µm²) | Reg. (ns) | All (ns) | MHz | M instr/s |
|---|---|---:|---:|---:|---:|---:|---:|
| Fixed | specu | 60,114 | 121,033 | 2.4809 | 2.9858 | 334.9 | 199.3 |
| Fixed | unified | 67,608 | 134,675 | 2.4286 | 2.8965 | 345.2 | 208.7 |
| Fixed | early | 67,798 | 135,565 | 3.8404 | 3.8404 | 260.4 | 168.5 |
| Fixed | combined | 74,199 | 147,893 | 3.6708 | 3.6708 | 272.4 | 179.4 |
| Default | specu | 59,491 | 108,022 | 2.9591 | 2.9591 | 337.9 | 201.1 |
| Default | unified | 72,327 | 118,175 | 2.8379 | 2.8379 | 352.4 | 213.0 |
| Default | early | 65,490 | 119,894 | 4.7124 | 4.7124 | 212.2 | 137.3 |
| Default | combined | 76,339 | 129,445 | 4.7466 | 4.7466 | 210.7 | 138.8 |

The two flows use the same Yosys 0.52, Nangate45 typical library and
OpenSTA 2.0.17 constraints. `--direct` uses the fixed ABC script. The
other rows use the default ABC optimization sequence. Register arrays,
observation pins and core logic are included. An ideal 10 ns clock,
0.05 ns input slew, zero I/O delays and 5 fF loads define the comparison.
The scripts check the unused high counter bits reported as unconstrained
against actual constant ties. Frequency is 1000 divided by the longest
constrained setup time in ns, including ports. Estimated throughput is
that frequency times measured geometric mean IPC. These estimates exclude
external memory, placement, wiring and clock distribution.

With default ABC, unified issue improves estimated throughput from
201.1 to 213.0 million instructions/s at 9.4% more cell area. Its fixed
mapping also leads this group, at 208.7 million instructions/s. The
longest fixed path on both commit-time builds ends at an observation
pin. The register-only columns show how much that endpoint matters.

The execute decision also controls which in-flight writes survive.
In the default map the longest path for `early` runs from the execute
instruction to the physical register file. For `combined` it ends at
the register-read stage. Moving the redirect earlier saves cycles, but
the extra logic lengthens the clock period in both flows. To equal
`specu` throughput, `combined` can afford a period only 10.67% longer.
The default estimate is 4.7466 ns against a break-even period of
3.2748 ns. The best IPC and best estimated throughput belong to
different configurations.
