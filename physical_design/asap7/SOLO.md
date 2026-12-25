# Consecutive commit groups on the last active hart

[SimulNyte](https://github.com/Ypologist/KryptoNyte/tree/d24730626f61327635bdbbe1ccb16a15d9a96756)
already sustains four independent ADDIs per clock in aggregate with two
or four active harts. With only one active hart, the same four issue
lanes deliver two. On a pop the local retirement snapshot still contains
the same row. The next edge discards that stale copy. Under contention
a second hart can use the empty commit opportunity.

## Make the promise local

[646d984](https://github.com/Ypologist/KryptoNyte/commit/646d984fe25eb9b0b2df034dd6107cf4f2b6555e)
adds the selectable `solo` configuration in [RiscvSimul.scala](../../rtl/SimulNyte/rv32i/src/main/scala/scabook/riscv/RiscvSimul.scala)
and [RiscvSpeculative.scala](../../rtl/SpecuNyte/rv32i/src/main/scala/scabook/riscv/RiscvSpeculative.scala).
One front end, four execution lanes, one commit arbiter and one ordered
data port are still shared. Each hart keeps its own eight four-slot ROB
rows, speculative and committed maps, physical file and predictor. Each
file grows from 64 to 80 names to cover the delay in returning old
names. Across 1/2/4 contexts that is 80/160/320 physical registers
and 32/64/128 ROB entries. Both the new state and the selection logic
are included in the cost.

```text
ordinary       sample head       → retire head       → discard duplicate
exclusive      sample plain head → retire this head  → retire successor
                                  sample successor
```

The active mask may only shrink between resets. `exclusive` requires
exactly one active bit. In that case only, a nonempty snapshot with
every live slot complete and no terminal slot can promise the next pop.
A store, load, misprediction or synchronous fault ends that permission.
A normal grant may have popped the sampled head just as competitors
park. The guard `promised || !pop` rules out this stale copy even on
the transition to one hart. Recovery clears the promise.

A promise selects the next row for payload, live bits, prefix stops and
ready bits together. It also allows a full-window exchange. Assertions
check grant ownership and pop, the sampled row number, valid live slots,
and that an overwritten row contains no pending or unaccepted work.
The ordinary prefix and shared arbitration paths remain in force for
multiple active harts. This scheme cannot be used with arbitrary wakeup
of parked harts without revisiting the guarantee.

## Measure at the common commit port

All streams rotate independent ADDI destinations over x1 to x31.
Subtract a 4,096-instruction run from a 32,768-instruction run per
active hart. Divide 28,672 times active harts by the change in
makespan. The simulator checks a per-hart retirement digest including
the three mailbox instructions. For two contexts, each digit below
is the total architectural retire count on that clock.

```text
cycle                  13 14 15 16 17 18 19 20
original, one active    4  0  4  0  4  0  4  0
Solo, one active        4  4  4  4  4  4  4  4
both, two active        4  4  4  4  4  4  4  4
commit owner with two   0  1  0  1  0  1  0  1
```

| Contexts | Active | Long clocks before → after | Aggregate incremental IPC | Longest full commit streak |
|---:|---:|---:|---:|---:|
| 1, 2 or 4 | 1 | 16,398 → 8,209 | 2 → 4 | 1 → 8,192 |
| 2 or 4 | 2 | 16,402 → 16,402 | 4 → 4 | 16,384 → 16,384 |
| 4 | 3 | 24,597 → 24,597 | 4 → 4 | 24,576 → 24,576 |
| 4 | 4 | 32,788 → 32,788 | 4 → 4 | 32,768 → 32,768 |

[The cross-core driver](https://github.com/Ypologist/KryptoNyte/blob/6907ddde2586f97c63f83a3aeae0d499e76a65bb/tests/sim/issue_study/cadence.py)
runs all active counts with `--smt` and the matching build directory.
For a single active hart, the long-run grant bins from zero through
four change from 8197/1/0/1/8199 to 8/1/0/1/8199. Retirement changes
from 8204/1/1/0/8192 to 15/1/1/0/8192. A 64-ADDI recurrence changes
from 267 clocks to 266. A separate 64-pair load/use test changes from
595 to 562 clocks, or 791 to 758 with delayed responses. Thirty-two
taken skips over wrong-path stores still take 465 clocks.

## Gate and replay

[SoloTransitionSpec](../../rtl/SimulNyte/rv32i/src/test/scala/scabook/riscv/SoloTransitionSpec.scala)
parks one hart, forces repeated wrap and destination reuse on the
survivor, then holds a store and returns a fault. Three sbt tests
passed. The gate also checked lint, the four shared execution lanes,
one context per configured hart, and 240 single-active, 480 concurrent
and 24 directed hart-runs with separate references. The architectural
set is 40 RV32I ELFs at each of two response schedules.

Use absolute scratch `W`, the Chapter 19 `IMAGES` and `ILP` directories
and the [ASAP7 environment](README.md). The control binaries and maps
in this comparison come from the original SimulNyte revision linked
above. Set `BASE` to its checkout. Generate the control with its
`bash tests/sim/check_simul.sh`. Use an existing verified D7 suite
and `--reuse-drain` to avoid rebuilding it, or let each gate prepare
its references.

```bash
set -euo pipefail
export LC_ALL=C ASAP7_OUT="$W/mapped"
bash tests/sim/check_simul.sh --solo-mode
pd="$PWD/physical_design/asap7"
p="$PWD/rtl/SimulNyte/rv32i"
for n in 1 2 4; do
  name=solo$n
  "$pd/map.sh" "$name" RiscvSimul "$p/generated/$name"
  "$pd/sta.sh" "$ASAP7_OUT/$name"
  python3 "$pd/budget.py" "$ASAP7_OUT/$name" "$W/budgets/$name"
done
for mode in simul solo; do
  build="$PWD/tests/sim/build"
  if [[ $mode == simul ]]; then build="$BASE/tests/sim/build"; fi
  for group in single shared; do
    python3 tests/sim/issue_study/solo_study.py --mode "$mode" --build "$build" \
      --images "$IMAGES" --reference "$ILP/observations.csv" \
      --out "$W/jobs-$mode" --only "$group" --jobs 2
  done
done
```

The [comparison driver](../../tests/sim/issue_study/solo_study.py)
validates each image hash, trace, retired count, result and wait policy.
An optional original archive is accepted only for original single or
copy runs with an identical simulator hash. The single-hart control
must also reproduce D7's cycles. The shared subset covers CoreMark
copies and one four-job list at both compiler settings. For two harts
a barrier separates CoreMark and Dhrystone from statemate and nettle-aes.
For four harts all four start together. Compare sums of batch maxima,
never sums of individual service times.

## Timing is specific to the elaboration

Map with the public ASAP7 RVT TT cells at 0.70 V, 25 °C, 2 fF output
load, 50 ps input transition, zero I/O delays and a 1,000 ps ideal
clock. These figures exclude placement and routed parasitics.

| Design | Mapped cells | Flops | Area µm² | Register ps | All-path ps |
|---|---:|---:|---:|---:|---:|
| Original 1 | 207,263 | 22,945 | 19,619.35830 | 695.3453 | 772.1172 |
| Solo 1 | 228,143 | 23,991 | 21,247.11324 | 695.5427 | 772.3145 |
| Original 2 | 406,373 | 43,948 | 38,161.93986 | 817.1427 | 916.5400 |
| Solo 2 | 447,034 | 46,040 | 41,391.35154 | 915.5840 | 984.1993 |
| Original 4 | 799,078 | 85,940 | 74,878.94340 | 911.9418 | 1,009.7224 |
| Solo 4 | 881,655 | 90,124 | 81,323.98866 | 886.2726 | 994.1329 |

The one-context limit runs from a completion cause to a held write
value. On two contexts, `contexts_1.active_discard` reaches
`contexts_1.trap_tval[9]` through the shared retirement decision.
Both two-context implementations have the same limiting endpoints.
Solo takes 44.3579 + 851.1293 + 20.0971 ps on this path. The buffer contribution increases from
318.7710 to 390.0037 ps and the path grows from 21 to 22 levels.
The worst
four-context path is different. One hart's eligibility affects whether
a competitor can latch a write. Both run from
`contexts_2.active_discard` to `contexts_3.data_4[26]`. Solo takes 44.3579 + 823.1015 +
18.8135 ps. Both four-context paths have 24 levels and about 206 ps
in buffers. Logic mapping and buffering can change even for the same endpoint pair. A shorter
four-context period in this map is no general scaling law. In all six
designs the longest path including pins reaches a retirement data output.
All reported times use the register period.

## Contended work and the final hart

These are matched, checked batches with the same instructions on
each side. Times use the mapped register-to-register path. The
two-context copies test runs two jobs. The four-context copies test
runs four. Compare across context counts only in the mixed rows.

| Harts | Build | Work | Original clocks | Solo clocks | Original ms | Solo ms | Original IPC | Solo IPC |
|---:|---|---|---:|---:|---:|---:|---:|---:|
| 2 | O1 | Copies | 1,648,114 | 1,648,157 | 1.346744 | 1.509026 | 1.062 | 1.062 |
| 2 | O1 | Mixed | 6,040,348 | 5,889,182 | 4.935826 | 5.392041 | 1.015 | 1.041 |
| 2 | O3 | Copies | 1,627,810 | 1,627,799 | 1.330153 | 1.490387 | 1.056 | 1.056 |
| 2 | O3 | Mixed | 5,996,127 | 5,840,176 | 4.899691 | 5.347172 | 1.004 | 1.031 |
| 4 | O1 | Copies | 2,042,467 | 2,042,277 | 1.862611 | 1.810014 | 1.713 | 1.714 |
| 4 | O1 | Mixed | 4,667,669 | 4,575,168 | 4.256642 | 4.054846 | 1.313 | 1.340 |
| 4 | O3 | Copies | 2,010,463 | 2,012,531 | 1.833425 | 1.783651 | 1.710 | 1.708 |
| 4 | O3 | Mixed | 4,637,859 | 4,537,837 | 4.229457 | 4.021761 | 1.298 | 1.327 |

The mixed O1 batch retires 6,130,465 instructions. Solo 4 grants
from more than one hart on 767,891 clocks. Its mixed elapsed time
improves by 4.7% while its cell area grows by 8.6%. On Solo 2 the
mixed makespan drops by 151,166 clocks but the period penalty raises
estimated time by 9.2%. Keep the original policy as a separate
control. The change also increases the number of names during
contention. This experiment cannot isolate the exclusive rule from
that capacity change. There is no new power evidence.

## Complete one-hart comparison

| Build | Core | Retired | Clocks | Total IPC | GM IPC | Estimated ms |
|---|---|---:|---:|---:|---:|---:|
| Original | Simul 1 | 236,802,283 | 495,877,773 | 0.477542 | 0.464144 | 344.806279 |
| Original | Solo 1 | 236,802,283 | 486,878,624 | 0.486368 | 0.481532 | 338.644873 |
| O3 | Simul 1 | 232,590,208 | 487,977,801 | 0.476641 | 0.452856 | 339.313070 |
| O3 | Solo 1 | 232,590,208 | 479,467,489 | 0.485101 | 0.470337 | 333.490112 |

Every original image and all 21 source-backed O3 builds match the
same reference outputs, counts and retirement digests. All 43 finish
sooner on Solo 1 in this map. Total IPC divides totals. GM IPC gives
each image equal weight. The original total time saving is only 1.79%,
at an area increase of 8.30%. A single long stream of ready writers
can sustain the peak and still predict very little about practical
job completion.
