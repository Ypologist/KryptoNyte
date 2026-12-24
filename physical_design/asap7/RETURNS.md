# Do returns need a general target table?

Keep the same four-wide 32-entry D7 window and 80 physical registers as
[Sustained](RETIREMENT.md). Compare three independent increments.

| Mode | JALR predictor | Fallback on empty stack | Chisel revision |
|---|---|---|---|
| btbif | 32 full-tag last targets | No stack | [26bfb08](https://github.com/Ypologist/KryptoNyte/commit/26bfb082d6efbb14127bd785a46114a6305630c5) |
| ras | 8 links, then 32 full-tag last targets | BTB | [a382724](https://github.com/Ypologist/KryptoNyte/commit/a382724dcb486f6a3fa78dff8b5511453d292c6e) |
| stack | 8 links alone | Predict sequential | [042b8ad](https://github.com/Ypologist/KryptoNyte/commit/042b8ad170750e7a20cbe8b7f3b1c88579f851e4) |

The conditional predictor, direct jump adder, memory, software and
retirement contract remain fixed. The `stack` row asks how much of the
general table is needed after identifying returns. It removes four tag
reads and their comparisons. JALR without a prediction still redirects.

## Choose the depth

Check [the same frozen D7 retirement streams](https://github.com/glossner/Structured_Computer_Architecture/tree/b98d10a2a72a245fc4b8a1fb8aaf404d5dd3b340/Latex/chapter19/ilp)
against [the link-hint model](../../tests/sim/issue_study/stack_depth.cpp).
Start empty for each image. Record logical depth just before the instruction.
A JAL or JALR writing x1 or x5 pushes PC+4. A JALR through either register
pops first if its destination differs from the base. Thus the coroutine
form can pop and push. Only `jalr x0,0(x1)` and `jalr x0,0(x5)` consume
a predicted stack address here. Compare against the **following retired
PC**, including when a return straddles a trace input buffer. These
are architectural hint depths. They need not equal source call depth or
speculative hardware occupancy.

| Depth before return | Original 22 | O3 21 |
|---:|---:|---:|
| 1 | 87 | 19 |
| 2 | 154 | 154 |
| 3 | 238,129 | 256,364 |
| 4 | 1,233,309 | 827,954 |
| 5 | 642,423 | 1,072,761 |
| 6 | 491,114 | 415,339 |
| 7 | 146,685 | 144,908 |
| 8 | 99,289 | 99,283 |
| 9 | 1,740 | 1,740 |
| 10 | 690 | 690 |
| 11 | 120 | 120 |
| Total | 2,853,740 | 2,819,332 |

An eight-entry stack filled by a ninth call loses the oldest link and
keeps the newest eight. So a return from depth nine can still be correct.
The two cohorts each have 2,550 returns from depths 9–11, but just 123
pushes lose links. All 123 empty returns occur later in `sglib-combined`
at depths 3 (120), 2 (2) and 1 (1). For the original suite, four entries
gave 8,301 misses, eight gave 123, and sixteen gave zero. Eight is a
reasonable first choice. A larger stack could recover at most the last
123 in this immediate-training replay. It cannot correct a mispredicted
conditional branch.

## Mechanism and invariants

In [RiscvSpeculative.scala](../../rtl/SpecuNyte/rv32i/src/main/scala/scabook/riscv/RiscvSpeculative.scala),
`Window.returnDepth` selects zero or 2 to 32 entries. `ReturnState`
holds 30-bit word links and one valid bit each, with element zero always
the top. The two eight-entry copies use 496 bits in total. `ReturnHint`
classifies the encodings. `DeepWindow.ras` and `DeepWindow.stack`
select the two modes in `rtl/DeepNyte/rv32i/src/main/scala/scabook/riscv/GenerateDeep.scala`.

```text
fetch return class ┃ first predicted transfer → speculative pop/push ┃ carry target
                   ┃ held packet → no speculative mutation
EX2 sample row ┃ WB compare actual address ┃ accepted jump → committed pop/push
                                            ┃ cleanup on miss → copy committed stack
```

A speculative call may guide its return before the call reaches retirement.
A held packet cannot repeat the action. On a redirect the committed copy
includes the accepted jump. Cleanup follows one edge later and removes
younger actions. No instruction in the suffix of a fault changes that
copy. If code overwrites a link, the prediction may be stale. The exact
address captured for that row is checked with the independently computed
JALR result at WB. Mismatch ends the retirement prefix. A misalignment
takes the normal precise fault path. The single external memory port,
store boundary and RV32I trap interface are unchanged.

`RasPrecisionSpec.scala` uses actual x1/x5 nesting, a squashed call and
store, a deliberate stale return, a blocked older load with ten nested
calls, and a cold coroutine transfer. With a forty-cycle wait the test
requires one accepted response, eight validated stack hits, two empty
returns, no spurious requests, ordered PCs and the terminating breakpoint.
Both configurations exercise the same directed cases.

## Mapped stage budgets

ASAP7 RVT TT at 0.70 V and 25 °C, 1,000 ps ideal clock, zero I/O delays,
50 ps data input transition, 2 fF output load. All 168 inputs constrained.
BTB and stack observations use two pins each. The external scratchpad
is excluded and internal arrays map to cells.

| Mode | Outputs | Flip-flops | Mapped area µm² | R2R ps | All paths ps |
|---|---:|---:|---:|---:|---:|
| btbif | 749 | 26,530 | 23,724.84 | 694.6062 | 694.6062 |
| ras | 751 | 27,081 | 24,254.65 | 756.0355 | 756.0355 |
| stack | 749 | 24,949 | 22,288.18 | 658.3589 | 658.3589 |

The combined version makes `fPc_0[15] → stack_2_valid[0]` critical.
Selection must pass the tag check and earlier-lane priority before
mutating history. The path costs 61.8681 ps clock-to-Q, 674.0704 ps
logic and buffers, then 20.0971 ps setup. It has 22 levels, maximum
fanout 10 and 125.1892 ps of buffers. In stack-only mode the top valid
bit feeds itself through 18 levels in 656.2912 ps. The longest path
moves back to `results_2_data[3] → completion_2_ext.Memory[1][27]`
at 55.9627 + 583.6910 + 18.7050 ps. The 666.667 ps engineering target
is met only in the stack-only row of these three maps. No placement,
routing, power or silicon measurement is implied.

## Reproduce

Use the [BTB commands and trace manifest](https://github.com/Ypologist/KryptoNyte/blob/34c53ff132f153c2b5a901b079a2c1fbebb49757/physical_design/asap7/BTB.md#reproduce)
and the same inputs. On the stacked branch run the following after the
profile and before the RTL loop.

```bash
g++ -std=c++17 -O3 -Wall -Wextra -Werror "$study/stack_depth.cpp" -o "$W/stack-depth"
python3 "$study/stack_depth.py" --binary "$W/stack-depth" --manifest "$W/manifest.csv" \
  --reference "$ILP/observations.csv" --profile "$W/profile" --out "$W/profile/depth.csv"
```

The depth report requires the same return, empty and correct counts
as the separate tag/target replay. For the hardware use `btb btbif ras
stack` in the RTL loop. Reuse the two verified BTB outputs if available.
In a checkout preceding the flat/nested path update, point `--images`
at the flat `BUILD/PROGRAM.bin` layout, or make links to the verified
`BUILD/PROGRAM/code.bin` files in scratch. Run the stacked
`target_report.py` with the same arguments. It checks all four modes.
`btbHit` counts actual use of the BTB, excluding stack predictions.
`rasHit` counts a nonempty return prediction, including a stale one.
A missed indirect jump is an unpredicted jump or a wrong target.
Subtract `rasWrong` and `btbWrong` from the respective source totals to
count correct destinations. Every ratio uses dynamic instructions or
events summed over the specified cohort.
