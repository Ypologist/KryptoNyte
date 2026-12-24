# Acting on a correction before retirement

[Stack-only D7](https://github.com/Ypologist/KryptoNyte/tree/042b8ad170750e7a20cbe8b7f3b1c88579f851e4)
waits for the in-order prefix to accept a mispredicted instruction. On
the following cleanup edge it restores state and sends the corrected
address to fetch. Can the instruction port already contain that packet
when the old path is discarded?

## One independent change

[cd7f280](https://github.com/Ypologist/KryptoNyte/commit/cd7f280df4131995f0099ac8f271ea7ed3b5a344)
adds `Window.steer` in
[the shared Chisel core](../../rtl/SpecuNyte/rv32i/src/main/scala/scabook/riscv/RiscvSpeculative.scala)
and selects it as `DeepWindow.ahead` in
`rtl/DeepNyte/rv32i/src/main/scala/scabook/riscv/GenerateDeep.scala`.
Compare with `DeepWindow.stack`. These have the same four issue banks,
eight ROB rows, 80 physical registers, memory, 64 direction counters
and eight-entry return prediction. Neither has a general target table.

1. At WB each live, nonfaulting correction registers a request and
   actual next PC. Given simultaneous hints, choose the lowest-numbered
   requesting lane. This choice has **no architectural priority**.
2. Hold that address on the read-only instruction port with `fMask`
   clear. Existing work drains. Suppress further valid fetch packets
   until the in-order decision. A younger hint can arrive before an
   older instruction depending on a delayed load.
3. At cleanup, require a real retirement redirect and equality of all
   32 address bits. Resample the instruction words, faults, direction
   counters, return classes and adder inputs. Only a match can enable
   this packet for decode on the next cycle. Advance PC by 16 bytes.
   If the older correction differs, start from the normal recovery PC.
   If an older fault wins, admit nothing.
4. The in-order prefix still owns store authorization, predictor training
   and trap reporting. Cleanup restores the committed stack, map and
   name allocation before new decode can use them. No speculative
   checkpoint is restored at WB. A hint may stop wasted fetch but cannot
   restart useful rename while an older instruction waits.

```text
Stack  WB ┃ wait for head ┃ retire miss ┃ cleanup, set PC ┃ IF ┃ decode
Ahead  WB ┃ hold address  ┃ retire miss ┃ cleanup + IF     ┃ decode
         (valid mask zero until exact ordered validation)
```

## Observe the boundary

The first redirect in `speculation.S` with waits up to six cycles gives
the following timeline. PCs omit the common 0x80000000 base. Issued
instructions can be speculative. Use the retirement column to identify
completed work.

| Observation | Stack cycle | Ahead cycle |
|---|---:|---:|
| Commit branch at offset 0x40 | 40 | 40 |
| Cleanup of wrong path | 41 | 41 |
| Issue corrected group at 0x30, 0x34, 0x38 | 48 | 47 |
| Retire corrected group | 54 | 53 |
| Empty edges strictly between retirements | 13 | 12 |

In Ahead the branch issues on 17 and 0x30 is already at fetch on 23.
It remains there through 41. On 42 the port has advanced to 0x40.
Earlier address availability saves **one** cycle in this example.
Eighteen cycles of lead time do not imply eighteen saved cycles.

The original observer in `SpeculationSpec.scala` checked the address
after the cleanup edge. Its first run observed word 8 where word 4 was
expected. The reused packet was already present at cleanup. The test
now checks that same word 4 before the edge and the next four-word
packet afterward. The other configurations retain their original sample
point. `AheadPrecisionSpec.scala` holds a load for 40 cycles, tests a
matching hint, an older delayed branch overriding a younger correction
and an older load access fault. The last case requires cause 5, the
faulting PC, address zero, no retired instruction, no reuse and no store
request. The stack and row tests check overflow, nested calls, stalls,
reused rows, delayed memory, wrong-path effects and precise stops.

## Matched clock and area

| Design | Fetch ps | Stack ps | Completion ps | R2R ps | All ps | Flip-flops | µm² |
|---|---:|---:|---:|---:|---:|---:|---:|
| Stack | 560.30 | 656.29 | 658.36 | 658.3589 | 658.3589 | 24,949 | 22,288.18 |
| Ahead | 609.66 | 656.44 | 660.47 | 660.4660 | 660.4660 | 25,082 | 22,433.23 |

ASAP7 RVT TT, 0.70 V, 25 °C, ideal 1,000 ps reference, 50 ps input
transition, zero I/O delay, 2 fF per constrained output. There are 168
data inputs and 749 or 751 outputs including two new observations.
No routed wires, external memory timing, clock tree or power estimates.
The mapped path `results_1_data[3] → completion_1_ext.Memory[0][27]`
uses 55.3642 ps clock-to-Q, 586.3966 ps logic and buffers, and 18.7050 ps
setup, rounded independently. It contains 17 levels, peak fanout ten
and 172.9948 ps of buffers. The correction registers have a separate
409.5861 ps maximum. The new registers add 128 next-PC bits, four
requests and a single held-address flag. A runtime benefit requires a
cycle reduction greater than `1 − 658.3589 / 660.4660`, about 0.32%.

## What the earlier address buys

All 43 inputs match the reference image, result, instruction count
and full seven-word retirement digest. The 22 originals retire
236,802,283 instructions. The 21 O3 inputs retire 232,590,208. Within
each build, compare the same programs against the stack-only control.

| Inputs | Cycles before | Cycles after | Total IPC after | GM IPC after | Before ms | After ms |
|---|---:|---:|---:|---:|---:|---:|
| Original 22 | 450,043,341 | 438,030,354 | 0.5406 | 0.5259 | 296.290 | 289.304 |
| Matched O1 21 | 450,035,100 | 438,022,258 | 0.5406 | 0.5153 | 296.285 | 289.299 |
| Matched O3 21 | 442,877,558 | 431,028,198 | 0.5396 | 0.5136 | 291.572 | 284.679 |

Total IPC divides sums. GM weights each image equally. Estimated elapsed
time uses measured cycles at each design's mapped register period. Ahead
reduces total time by 2.36% for both the original and the O3 sets. Three
programs lose time in both sets, `crc32`, `nettle-aes` and `nettle-sha256`.
For `crc32` the gain in cycles is too small to cover the 0.32% longer period.

Every one of the 43 runs satisfies the same equation. Cycles saved equal
the reduction in empty recovery cycles and equal the number of validated
hints. On the original 22, 12,012,987 hints match and 186,965 give way to
a different correction. O3 has 11,849,360 matches and 190,075 different
corrections. Every redirect has a hint on these inputs. Even a long lead
saves only one edge because the packet cannot enter decode before cleanup.

## Where further work can help

For the original 22, count the 438,030,354 cycles in separate ways.

* **Control occupancy.** Exclude 12,199,952 cleanup edges. The remaining
  edges average 3.74 incomplete live conditional or indirect transfers,
  peak 16. At least two are present on 68.95% of those edges. At least
  two reach WB together on 0.77%. The first figure includes controls in
  progress whose result has yet to be recorded in the ROB.
* **Issue.** At least two controls including direct jumps receive grants
  on 0.90% of all cycles. Four control grants occur 2,552 times. The
  front end follows at most the first predicted transfer in one packet.
  A multi-branch execution window does not provide four taken targets.
* **Slots.** Of 1,752,121,416 issue slots, 48,799,808 are cleanup,
  200,322,896 have no waiting work, 763,452,236 have pending but no
  eligible work, 300,209,843 lack enough eligible instructions,
  61,009,551 are lost to bank conflicts and 141,524,799 are grants in
  excess of the 236,802,283 useful retirements. This partition sums
  exactly. No eligible work is a symptom that includes dependency latency.
* **Backpressure and commit.** A full ROB blocks dispatch on
  120,502,513 cycles. There are no PRF stalls. Empty intervals between
  a retiring miss and renewed retirement span 146,586,389 cycles, about
  33.465% of the run. Memory conflicts occur on 6,895,213 cycles. These
  measurements overlap the issue partition and each other.

Conditional direction accounts for 12,185,806 of 12,199,952 remaining
redirects. Another address buffer can do little about these. A distinct
experiment can begin corrected execution before the miss retires, keeping
the valid older prefix and restoring rename, memory and return history.
It must pay for checkpoints, tolerate an older fault or delayed branch
and remeasure the clock. The present measurements establish no speedup
for that design.

## Reproduce

Prepare the [BTB measurements](https://github.com/Ypologist/KryptoNyte/blob/34c53ff132f153c2b5a901b079a2c1fbebb49757/physical_design/asap7/BTB.md#reproduce)
and [the two stack controls](https://github.com/Ypologist/KryptoNyte/blob/7e728d20232014bef2fe77ce70e17ac5db00e4ff/physical_design/asap7/RETURNS.md#reproduce).
Use the same directories, `stack` test output and read-only input images.
The observer is compiled against the Verilator 5.032 model objects and
the checked Chapter 19 probe. It adds no synthesized ports. Use verified
flat images `$IMAGES/BUILD/PROGRAM.bin` on the stacked checkout.

```bash
bash tests/sim/check_window.sh ahead
"$pd/map.sh" ahead RiscvSpeculative "$project/generated/ahead"
"$pd/sta.sh" "$ASAP7_OUT/ahead"
python3 "$pd/budget.py" "$ASAP7_OUT/ahead" "$W/budgets/ahead"
bash "$study/retirement_probe.sh" ahead
python3 "$study/test_steering.py" -v
python3 "$study/retirement.py" --images "$IMAGES" --reference "$ILP/observations.csv" \
  --sim "$W/bin/probe" --probe-all --out "$W/ahead" --jobs 5
python3 "$study/target_report.py" --work "$W" --reference "$ILP/observations.csv" \
  --mapped "$ASAP7_OUT" --budgets "$W/budgets" --liberty "$ASAP7_LIB" \
  --lef "$LEF" --controls "$CONTROLS" --out "$W/results"
```

The ordinary and observed drivers must agree on all counters, image,
retirement hash, count and result on Dhrystone O1, Dhrystone O3 and
the DSP image. `redirect.csv` verifies the ELF timeline. `steering.csv`
counts matching, different and absent hints, issue grants and runtime.
The five `controlIssue` bins include Bxx, JAL and JALR grants, including
wrong-path work. Count simultaneous grants separately from predictions.

`window.csv` records per-image stalls and control occupancy.
`unresolvedN` counts cycles with N live conditional or indirect entries
still missing their ROB completion bit before the edge. The direction
may already have been calculated. `resolvedN` counts those reaching
WB that cycle. Both exclude cleanup cycles, completed-but-unretired
controls and direct JAL. Sample the old live bits and dispatch history
before recording a simultaneous tail replacement. These histograms
measure backend occupancy and comparisons. They do not count correct
predictions, checkpoints or taken branches fetched together.
