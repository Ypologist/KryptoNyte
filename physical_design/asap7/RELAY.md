# When can a dependent instruction issue?

Start at [D7 Ahead](https://github.com/Ypologist/KryptoNyte/tree/75cb9a87beab48ce8309e9cbb7d120c7a2235840).
Its Sustained retirement path already accepts four independent ADDIs on
each successive edge. Keep the 32-entry ROB, 80 physical names, four
issue banks, ordered data port, eight-entry return stack and redirect
hint. There is no multiplication or fusion in this experiment.

## Follow a physical name

The changes are in [RiscvSpeculative.scala](../../rtl/SpecuNyte/rv32i/src/main/scala/scabook/riscv/RiscvSpeculative.scala)
and [GenerateDeep.scala](../../rtl/DeepNyte/rv32i/src/main/scala/scabook/riscv/GenerateDeep.scala).
`DeepWindow.relay` and `DeepWindow.tag` select the two settings.
The pipeline registers stay in the same places. A grant names the
producer before its result is valid.

```text
edge from grant   +0       +1       +2       +3       +4       +5
producer          grant    read     EX1      EX2      WB       saved
Ahead announces                     yes
consumer                                              grant    read
Relay/Tag consumer                  grant    read     EX1
one later                                    grant    read     EX1
```

* [Relay](https://github.com/Ypologist/KryptoNyte/commit/0c553aff2d039f37f40d5f1c6f3124c04d08895d)
  takes `announce` from `scheduled(i)` on grant. A fixed-latency writer
  can wake the following selection before the file contains its value.
  `operand` compares the consumer's physical name with valid EX2 and WB
  destinations at read. One edge later those two producer ages correspond
  to the WB result and the saved WB result. Register the one-hot selects
  with the file read. An older value comes from the file. Each source has
  its own select. Both consumers above see the same ALU result.
* [Tag](https://github.com/Ypologist/KryptoNyte/commit/9486f75220908205f508b825af3f5d02b08b1445)
  moves `announce` to the registered grant at read. `available` checks
  these four physical destinations in parallel with `busy` while forming
  `awake`. The one-cycle match bridges the later scoreboard update.
  This removes grant arbitration from the long path to `busy`.
* Neither setting anticipates a load. Zero is never bypassed. A result
  consumed speculatively has no authority to write memory or retire.
  Cleanup clears the promised masks. The `due` and `expected` assertions
  check the exact per-lane writeback masks, including canceled promises.
  Simultaneous matches of a live source are illegal.

## Observe the difference

Use [the cadence driver](../../tests/sim/issue_study/cadence.py) at
[9f93118](https://github.com/Ypologist/KryptoNyte/tree/9f931189828efd24105db3e6f75d7ba4a48270e8).
One zero-wait run rotates `addi rd,x0,imm` through x1 to x31.
Divide 28,672 by the cycles added between 4,096 and 32,768 instructions.
Both images retain three mailbox instructions. The second run repeats
`addi x1,x1,1` 64 times. Its first grants are 7, 11, 15, 19 in Ahead
and 7, 9, 11, 13 in both trials. A chain with 63 producer transitions
saves exactly 126 clocks. The other probes are 64 load/use pairs
and 32 taken branches over observable wrong-path stores.

| Setting | Independent IPC | Chain clocks | Load/use | With waits | Taken |
|---|---:|---:|---:|---:|---:|
| Ahead | 4.000 | 266 | 562 | 758 | 433 |
| Relay | 4.000 | 140 | 560 | 756 | 431 |
| Tag | 4.000 | 140 | 560 | 756 | 431 |

The wait schedule adds 196 clocks on 65 transfers. Every cycle including
fill, drain and zero grants contributes to the histograms. Speculative
grants can include instructions beyond the terminal store. Separately
compare every retirement to a seven-word reference and check every
acknowledgment. The long Tag run takes 8,207 clocks. Its zero through
four grant bins are 6/1/0/1/8199 and retire bins are 13/1/1/0/8192.

## Where the delay went

| Setting | Scoreboard ps | Grant ps | Partial ALU ps | Completion ps | R2R ps | Cell area µm² |
|---|---:|---:|---:|---:|---:|---:|
| Ahead | 556.1343 | 619.2738 | 561.7015 | 660.4660 | 660.4660 | 22,433.22540 |
| Relay | 845.4205 | 692.3472 | 663.8330 | 679.4829 | 845.4205 | 22,828.88286 |
| Tag | 556.0896 | 630.0136 | 664.1590 | 679.4829 | 679.4829 | 23,211.60786 |

These are maxima by destination, including clock-to-Q and setup. Use
the [same mapped flow](RETIREMENT.md) at ASAP7 RVT TT, 0.70 V, 25 °C,
2 fF load, 50 ps input transition, zero I/O delay and a 1,000 ps ideal
clock. The all-path and register limits agree for all three. No placed
wires, clock tree, SRAM timing or signoff are included.

Relay runs from `pending_1[2]` to `busy[12]` in
44.3579 + 792.5909 + 8.4717 ps. Of this, buffers cost 217.9875 ps.
Tag's limit is now `results_1_data[27]` to
`completion_3_ext.Memory[0][27]` in 48.5742 + 612.2035 + 18.7050 ps.
Peak fanout along each path is ten. Tag misses a 666.667 ps budget by
12.8159 ps. Compare elapsed time using each setting's own period.

## Replay

Use [the retirement environment](RETIREMENT.md) with absolute paths
`IMAGES`, `ILP` and new scratch `W`. The original 22 images and the
21 separate `-O3` builds use unchanged inputs. The historical FIR/dot
image has no matched source rebuild. Keep its row only in the original set.

```bash
set -euo pipefail
export LC_ALL=C ASAP7_OUT="$W/mapped"
mkdir -p "$W/tmp"
export TMPDIR="$W/tmp"
pd="$PWD/physical_design/asap7"
p="$PWD/rtl/DeepNyte/rv32i"
s="$PWD/tests/sim"
for name in ahead relay tag; do
  bash tests/sim/check_window.sh "$name"
  python3 "$s/issue_study/retirement.py" --images "$IMAGES" \
    --reference "$ILP/observations.csv" --sim "$s/build/${name}_sim" \
    --out "$W/$name" --jobs 2
  "$pd/map.sh" "$name" RiscvSpeculative "$p/generated/$name"
  "$pd/sta.sh" "$ASAP7_OUT/$name"
  python3 "$pd/budget.py" "$ASAP7_OUT/$name" "$W/budgets/$name"
done
python3 "$s/issue_study/cadence.py" --build "$s/build" \
  --out "$W/controls" ahead relay tag
```

For each new setting the gate passed five sbt tests, Verilator lint,
40 RV32I architectural programs against Spike with a second variable-wait
pass, and four directed programs at two delays. `RelayBypassSpec.scala`
checks live forwarding ages, two sources and a delayed load feeding a
store. `AheadPrecisionSpec.scala` checks the ordering of a delayed fault,
younger redirect and speculative work.

## Compare equal work

| Build | Machine | Retired | Cycles | Total IPC | GM IPC | Estimated ms | Faster images vs Ahead |
|---|---|---:|---:|---:|---:|---:|---:|
| Original | Ahead | 236,802,283 | 438,030,354 | 0.540607 | 0.525878 | 289.304156 | — |
| Original | Relay | 236,802,283 | 355,208,533 | 0.666657 | 0.629134 | 300.300576 | 3/22 |
| Original | Tag | 236,802,283 | 355,208,533 | 0.666657 | 0.629134 | 241.358124 | 20/22 |
| O3 | Ahead | 232,590,208 | 431,028,198 | 0.539617 | 0.513626 | 284.679470 | — |
| O3 | Relay | 232,590,208 | 349,546,565 | 0.665406 | 0.610759 | 295.513832 | 2/21 |
| O3 | Tag | 232,590,208 | 349,546,565 | 0.665406 | 0.610759 | 237.510914 | 19/21 |

Every image hash, mailbox result, instruction count and full ordered
retirement digest matched. All 43 Relay and Tag counter logs also
match byte for byte. Total IPC divides the total count by total
clocks. GM weights each program equally. For suite time, multiply
total cycles by that machine's register path in ps and divide by 1e9.

Relay saves 18.91% of the original clocks but raises estimated time
by 3.80%. Keep it to show the feedback cost. Tag saves 16.57% of
the original estimated time at 3.47% more cell area than Ahead.
The clock cost outweighs its savings on Dhrystone and nsichneu at
both compiler settings. Original CoreMark changes from 1,393,069
to 1,149,899 clocks, crc32 from 12,786,716 to 8,233,646.

Tag still leaves opportunities unused. In the original cohort it
grants 391,656,713 instructions and retires 236,802,283. The difference
is 154,854,430 speculative or unfinished grants. Another 1,029,177,419
slots receive no grant. Their sum with useful instructions is exactly
four times the elapsed clocks. The full-ROB signal falls from
124,430,770 clocks in Ahead to 63,198,462. The redirect count remains
12,199,952. Of Tag's 215,236,752 empty retirement clocks, 146,563,262
occur between a retiring correction and the next retirement. These
clock counts overlap the slot accounting.

Even if one simply removed those empty intervals, leaving every
other clock untouched, the ratio would reach only 1.135 IPC.
A better predictor also changes which instructions occupy the
window. This subtraction is an accounting illustration. The next
test should control correct-path supply and early, safely ordered
load execution separately and together. Neither is enabled here.

## Contrast wider and narrower designs

[6907ddd](https://github.com/Ypologist/KryptoNyte/commit/6907ddde2586f97c63f83a3aeae0d499e76a65bb)
exercises the individual SpecuNyte controls and every active count
in the one-, two- and four-context SMT builds. With the relevant
simulators built, the same driver takes scalar names in one call
or `--smt` and the matching hardware names in another. For example:

```bash
python3 tests/sim/issue_study/cadence.py --build tests/sim/build \
  --out "$W/banks" specu unified early combined balanced pair32 quad32 quad64
```

In order, widths one through four sustain 1, 2, 2.99979 and 4.
ReorderNyte sustains one. SpecuNyte and the same-width controls
sustain two, Quad32 and Quad64 sustain four. On the 32 taken skips
Specu and Unified take 302 clocks each. Early and Combined take 238.
The 64 clocks saved agree with the drop in empty commit clocks after
correction from 256 to 192. No retirement repair was indicated on
these designs. The older ten-stage Deep and Retimed, and the
single-active SMT case, have independent causes and separate trials.
