# Let younger correct-path work re-enter the window

[Ahead](AHEAD.md) parks a candidate fetch PC until architectural recovery.
[The checkpoint experiment](https://github.com/Ypologist/KryptoNyte/commit/e55f2d9ed43f7cb8b8d26fd404dae6499e8d84a6)
uses the same four lanes, eight rows of four instructions, 80 physical names,
64 direction counters, eight-entry return predictor, single retirement
memory service and one predicted transfer per packet. It changes when a
corrected conditional path can **issue**.

```text
Ahead       WB hint -> park -> wait for head -> cleanup -> deliver packet
Checkpoint  WB miss -> cut at branch -> restore -> dispatch/issue on new path
                     older entries continue -> ordered retirement or full cleanup
```

In [RiscvSpeculative.scala](../../rtl/SpecuNyte/rv32i/src/main/scala/scabook/riscv/RiscvSpeculative.scala),
`Window.checkpoint` saves one post-rename map per dispatched row.
On a single eligible conditional correction, the registered WB record
identifies its row, lane, corrected PC and preceding store. Stop dispatch
and grants at the cut. Keep the circular prefix through the branch.
For a partially killed row, walk its discarded writers in reverse lane
order, restoring their predecessor names. This also handles multiple
writes of the same architectural register. Restore return prediction
state from the packet checkpoint. Recompute ownership from the committed
map, live destinations and the retirement/release pipeline so concurrent
older retirements do not leak registers.

An older unresolved branch may later discard this recovery. An accepted
older fault has priority, including a memory error on the same edge as a
younger hint. The original head-only memory port prevents speculative
stores from leaving the processor. A surviving corrected branch retires
once without triggering another flush. Multiple simultaneous requests,
indirect misses and overlapping restore use the conservative path.
This supports multiple outstanding control decisions and corrected-path
execution. It does not fetch multiple taken targets together.

## A trace that distinguishes the mechanisms

The `speculation` ELF with `--wait-cycles 6` is checked against Spike.
PCs below are offsets from 0x80000000. A grant alone does not imply
that its instruction will retire.

| Cycle | Checkpoint observation |
|---:|---|
| 17 | Conditional at 0x40 issues. |
| 22 | Older load waits, conditional correction discards a suffix, no issue. |
| 23 | PC is 0x30. Nine destination names survive. |
| 27 | The older memory transaction completes. |
| 29 | Corrected 0x30 issues. |
| 38 | A second repair occurs before the first branch retires. |
| 40 | 0x40 retires as already repaired. |
| 41 | No retirement and no additional redirect. |
| 42 | 0x30 retires in order. Ahead reaches it at cycle 53. |

Check the cycle-level assertions in [checkpoint_report.py](../../tests/sim/issue_study/checkpoint_report.py).
[1461939](https://github.com/Ypologist/KryptoNyte/commit/1461939c8b3be5b89c66d23dbe36d2be49358668)
separates speculative repairs from late corrections. A canceled repair
counts toward redirects but never toward retired misses. Accepted
mispredictions = repaired misses that retire + late corrections.
Redirects = all repairs + late corrections. Recovery bubbles use gaps
in architectural retirement.

## Failed alternatives and timing budget

The initial test assumed every correction would reach retirement.
It also failed to model an older kill invalidating EX/WB. Correcting
those assumptions exposed a real collision. On the edge that an older
fault was accepted, an erroneous younger redirect could be visible for
one cycle. The directed delayed-error test reproduced this pulse.
The rejected trial mapped to 947.6605 ps from `wbCorrection_1_REG` to
`prf_32[0]` and 27,051.703 µm². The corrected launch explicitly checks
older terminal conditions. The four Scala cases, Verilator lint, 40
zero-wait and 40 variable-wait architectural ELFs against Spike and
eight directed executions passed.

Using [the matched mapping flow](README.md), the corrected head-to-PC
path becomes 63.6875 ps C-Q + 1,046.1798 ps logic + 20.0977 ps setup =
**1,129.9651 ps** from `head[1]` to `pc[0]`. There are 27 levels and
three buffers totaling 262.6419 ps. The head also controls PRF write
(1,063.7406 ps), pending state (1,007.2763 ps) and rename state
(1,000.4285 ps). The memory-error input reaches the PC in 1,002.0351 ps.
Register-to-output reaches 945.9109 ps. Both the register-only and
overall maxima are 1,129.9651 ps. The mapped cell area is 27,067.201 µm²
(288,690 cells and 30,693 flops). This is unplaced ASAP7 RVT TT
at 0.70 V, 25 °C, 2 fF loads, an ideal 1,000 ps clock, 50 ps input
transition and zero I/O delays. The design misses that constraint.

## Reproduction

First reproduce [the Ahead controls](AHEAD.md) and keep their reports
in `$W/results`. Use the same images, manifests and tool versions.

```bash
bash tests/sim/check_window.sh checkpoint
"$pd/map.sh" checkpoint RiscvSpeculative "$project/generated/checkpoint"
"$pd/sta.sh" "$ASAP7_OUT/checkpoint"
python3 "$pd/budget.py" "$ASAP7_OUT/checkpoint" "$W/budgets/checkpoint"
python3 "$study/retirement.py" --images "$IMAGES" --reference "$ILP/observations.csv" \
  --sim tests/sim/build/checkpoint_sim --out "$W/checkpoint" --jobs 5
python3 "$study/checkpoint_report.py" --work "$W" --reference "$ILP/observations.csv" \
  --mapped "$ASAP7_OUT" --budgets "$W/budgets" --liberty "$ASAP7_LIB" \
  --lef "$LEF" --controls "$W/results" --out "$W/results-checkpoint"
```

`timeline.csv` checks the delayed-load example. `stages.csv` and
`timing.csv` bind the mapping to the generated hardware. `suite.csv`
validates the control images, ordered retirement digests, program-specific
result, branch classes, grant bins, recovered and canceled repairs.
`summary.csv` separates the original 22 from the 21 source-backed O1
and O3 cohorts. All speedups use total cycles times each design's own
register-to-register period.
