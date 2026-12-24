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
