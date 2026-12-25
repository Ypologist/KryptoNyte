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

## Equal-work comparison with Ahead

The original 22 programs retain 236,802,283 ordered retirements. Checkpoint
saves 17,844,279 of Ahead's 438,030,354 cycles. Of those savings,
17,307,533 come from shorter empty retirement gaps. Of 12,272,669
speculative conditional repairs, 173,566 are themselves canceled.
This improves weighted IPC from 0.541 to 0.564. At 1,129.9651 ps the
estimated time rises from 289.304 to 474.796 ms. The clock would have
to stay below 688.51 ps for the cycle savings to pay. Reject this
implementation for elapsed time. Keep it as a correctness control.
The 21 rebuildable O3 programs similarly take 413,419,430 clocks
(467.150 ms). None of the 43 runs beats Ahead in estimated time.

| Program | Original cycles | O3 cycles | Original speedup vs Ahead | O3 speedup vs Ahead |
|---|---:|---:|---:|---:|
| aha-mont64 | 14,137,054 | 14,137,054 | 0.621 | 0.621 |
| coremark | 1,279,275 | 1,273,137 | 0.636 | 0.631 |
| crc32 | 12,783,762 | 12,783,762 | 0.585 | 0.585 |
| cubic | 57,000,393 | 56,868,541 | 0.618 | 0.618 |
| dhrystone | 32,703 | 24,950 | 0.601 | 0.600 |
| edn | 73,153,161 | 72,125,452 | 0.601 | 0.600 |
| huffbench | 6,436,303 | 5,892,202 | 0.611 | 0.614 |
| matmult-int | 67,643,397 | 67,530,465 | 0.607 | 0.607 |
| minver | 24,316,427 | 22,392,570 | 0.622 | 0.624 |
| nbody | 52,336,036 | 52,168,670 | 0.612 | 0.611 |
| nettle-aes | 3,893,870 | 3,888,029 | 0.595 | 0.593 |
| nettle-sha256 | 6,563,042 | 6,444,254 | 0.591 | 0.590 |
| nsichneu | 9,071,790 | 9,071,726 | 0.595 | 0.595 |
| picojpeg | 9,118,782 | 8,513,241 | 0.601 | 0.598 |
| qrduino | 13,682,519 | 13,335,427 | 0.612 | 0.614 |
| rv32i_bench | 7,925 | — | 0.597 | — |
| sglib-combined | 7,444,023 | 7,083,988 | 0.604 | 0.604 |
| slre | 5,418,484 | 5,465,798 | 0.614 | 0.628 |
| st | 33,881,744 | 33,762,746 | 0.610 | 0.610 |
| statemate | 2,903,820 | 2,782,105 | 0.600 | 0.608 |
| ud | 8,366,736 | 7,154,054 | 0.644 | 0.651 |
| wikisort | 10,714,829 | 10,721,259 | 0.607 | 0.608 |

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
