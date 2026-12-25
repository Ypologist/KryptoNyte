# Choosing a target predictor for DeepNyte

Compare with [Sustained](RETIREMENT.md) at
[26d9f79](https://github.com/Ypologist/KryptoNyte/tree/26d9f79c87e7ebcb40d4be4e0e485c8dde175a47).
Each packet has four consecutive words. Each lane can resolve a control
transfer, including several branches from different outstanding packets
on one cycle. The front end follows just the first predicted transfer
and masks its suffix. A taken prediction also discards a sequential fetch.
More resolution units do not provide multiple fetch streams.

## Reading four issue slots

Run [issue_account.py](../../tests/sim/issue_study/issue_account.py)
on the original 22 D7 and Sustained observer runs. Use these commands
after the control study, before changing the replay workspace.

```sh
python3 tests/sim/issue_study/issue_account.py --reference "$ILP/observations.csv" \
  --observed "$W/observed/runs.csv" --controls "$W/retirement" --out "$W/slots.csv"
```

Count four opportunities for every cycle, including the redirect cleanup
edge. For any other edge, intersect each bank's pending bits with its
registered eligibility bits, then cap the total at four. The difference
between this capped count and actual grants measures lost slots in the
banked selector. Finally split actual grants into useful retirements and
excess work, which includes wrong-path execution and unfinished work at
the signature. These single-operation cores have no fusion or retries.

| Disjoint slots | D7 | Sustained | Sustained share |
|---|---:|---:|---:|
| Redirect cleanup edge | 60,214,276 | 60,214,276 | 3.09% |
| No pending operations | 306,436,216 | 305,255,812 | 15.67% |
| Waiting, none eligible | 797,161,764 | 780,437,424 | 40.07% |
| Missing slots with one to three eligible | 330,881,562 | 316,598,642 | 16.26% |
| Ready operations in the same bank | 65,707,481 | 65,563,868 | 3.37% |
| Grants in excess of retirements | 186,307,510 | 182,642,191 | 9.38% |
| Retired instructions | 236,802,283 | 236,802,283 | 12.16% |

In Sustained, control transfers waited 9.85 cycles on average from
dispatch to grant and 8.13 more from grant to retirement. These
intervals overlap. The 13 empty **retirement cycles** per redirect
include useful issue work. They occupy 40.19% of cycles, a different
denominator from the slot table. Avoid summing the percentages.
Underutilization with zero eligible operations includes operand readiness,
registered wakeup and speculation. The bucket does not attribute all of
that time to true data dependencies.

## Which target is missing?

The 64 two-bit conditional counters, initially weakly not taken, train
at retirement. The decoder can already add the direct JAL or branch
displacement to the PC. For a JALR the correct target depends on a register.
D7 predicts none of these taken. Every such jump causes a redirect,
even if its address happens to be PC+4. A taken-to-fallthrough conditional
also needs the retirement direction bit to distinguish the two outcomes.

On the original 22 runs the D7 counters and seven-word retirement records
give 236,802,283 retired instructions. Count each image/PC separately.
The top eight sites in each row are chosen by executions, with no aggregation
of unrelated functions that link at the same address.

| Kind | Executions | Sites | Site/target pairs | Multi-target sites | Top 8 executions |
|---|---:|---:|---:|---:|---:|
| Conditional | 61,274,448 | 2,941 | 2,941 | 0 | 38,706,800 |
| Direct JAL | 3,562,564 | 1,882 | 1,882 | 0 | 1,104,469 |
| All JALR | 2,867,763 | 374 | 1,337 | 140 | 2,113,887 |
| Of which canonical returns | 2,853,740 | 363 | 1,302 | 136 | 2,113,887 |
| Remaining JALR | 14,023 | 11 | 35 | 4 | 14,006 |

Conditional targets count the encoded branch destination, excluding
fallthrough. There were 33,755,526 true positives, 15,333,116 true
negatives, 5,222,171 missed taken branches and 6,963,635 wrongly
predicted taken branches. Conditional direction accuracy was 80.113%.
Every direct JAL was correctly predicted. Conditional misses and JALRs
give 15,053,569 redirects, 63.570 per 1,000 instructions. Just 27 sites
account for 90% of dynamic indirect jumps.

## Replay before building

[The trace study](../../tests/sim/issue_study/btb_profile.cpp)
checks actual next PCs, including the low-bit clear on JALR. Use
architectural order, start empty for each image and repeat that same
stream once without resetting for the warm pass. Use the low word-PC
bits to select a set, compare the **entire** PC and compare its previous
target with the resolved address **before** updating. Two ways use LRU
at the same total capacity. No wrong-path access or delayed training is
modeled. The `taken` stream additionally admits direct and conditional
destinations under oracle direction. It answers a different capacity
question. The selected hardware uses `jalr` only.

A reuse distance counts distinct intervening PCs in the chosen stream.
A miss at first reference is compulsory. A subsequent miss with distance
at least the total capacity would also miss in a fully associative LRU
cache. Count it as capacity, and any remaining miss as conflict. Count
a matching PC with a stale target separately. These are counts of actual
table misses, so a set that protects an entry beyond the fully associative
LRU horizon need not miss. Per-image histograms include distance -1 for
first references.

| Entries × ways | Cold | Capacity | Conflict | Hit, wrong target | Correct target |
|---|---:|---:|---:|---:|---:|
| 8 × 1 | 374 | 64,896 | 172,818 | 1,469,317 | 1,160,358 |
| 16 × 1 | 374 | 4,478 | 85,346 | 1,604,526 | 1,173,039 |
| 32 × 1 | 374 | 0 | 38,415 | 1,634,288 | 1,194,686 |
| 32 × 2 | 374 | 0 | 20,849 | 1,644,122 | 1,202,418 |
| 64 × 1 | 374 | 0 | 20,968 | 1,646,008 | 1,200,413 |
| 64 × 2 | 374 | 0 | 70 | 1,653,093 | 1,214,226 |
| 128 × 1 | 374 | 0 | 9,280 | 1,648,723 | 1,209,386 |
| 256 × 1 | 374 | 0 | 2,763 | 1,651,982 | 1,212,644 |
| 512 × 1 | 374 | 0 | 22 | 1,653,106 | 1,214,261 |
| 1,024 × 1 | 374 | 0 | 19 | 1,653,108 | 1,214,262 |

Choose 32 direct-mapped entries. On the cold pass this is the first
tested direct size with zero capacity misses on the original cohort.
98.65% of JALRs match a tag but only 41.66% supply the correct target.
Adding a second way gains 7,732 correct targets. Scaling to 1,024 direct
entries gains 19,576, just 0.083 redirects per thousand instructions.
At 32 × 1 the warm pass gives 1,194,822 correct. On 21 source-matched
O3 images 32 × 1 gives 26.71% correct and 1,024 × 1 gives 27.79%.
A callee can return to many sites. Repeating its most recent destination
is a poor substitute for remembering its callers.

## Two implementations with identical visible operation

In `rtl/DeepNyte/rv32i/src/main/scala/scabook/riscv/GenerateDeep.scala`,
`DeepWindow.btb(size)` accepts powers of two from 4 to 1,024. Zero in
`Window.btbEntries` keeps the original implementation. The changes in
[the shared Chisel source](../../rtl/SpecuNyte/rv32i/src/main/scala/scabook/riscv/RiscvSpeculative.scala)
are confined to a selectable D7 path.

* [btb, 64d796f](https://github.com/Ypologist/KryptoNyte/commit/64d796f3fdd61aefe404559a6999c868844b76a2)
  reads four consecutive indices. IF captures valid, tag and word target
  on advance. Decode checks the lane PC, opcode, function and fetch error.
  `predictedRows` carries the selected address through decode, reservation
  and dispatch. A single word target per ROB row suffices. Issue proceeds
  normally. EX2 samples the saved target by row. WB compares all 32 bits
  against the actual address and makes a mismatch terminal. A misaligned
  target traps. No faulting or squashed jump trains the table.
* [btbif, 26bfb08](https://github.com/Ypologist/KryptoNyte/commit/26bfb082d6efbb14127bd785a46114a6305630c5)
  transfers just the type/error predicate across the IF register. A held
  packet holds the predicate along with the table read. An assertion
  checks equality to the original test. Both designs register a training
  write only from an accepted jump. The table sees that write on the
  following edge. A read at that edge samples the prior contents.
* A hit ends prediction in the packet. An unpredicted JALR ends the
  accepted prefix. `PopCount(train) <= 1` asserts the invariant allowing
  the simulator to attribute a hit or wrong target to a unique retiree.
  The 32 entries store 32 × (1 valid + 25 tag + 30 target) = 1,792 bits
  before read ports, prediction history and training registers.

```text
btb    IF read ┃ decode type + tag + priority → PC ┃ reserve ┃ dispatch
btbif  IF read + type ┃ decode tag + priority → PC ┃ reserve ┃ dispatch
both   row + predicted target → EX2 sample ┃ WB compare → accepted jump ┃ train
```

## Matched mapped delays

ASAP7 RVT TT, 0.70 V, 25 °C, 1,000 ps ideal clock, zero I/O delays,
50 ps input transitions, 2 fF output load. Same 168 inputs. The two BTB
observations bring the output count from 747 to 749. No physical wires,
clock tree, extracted parasitics, power model or signoff claim. Register
files, target table and queues are mapped logic. The external image and
scratchpad are outside the mapped core.

| Design | Fetch to PC ps | Table read ps | R2R ps | All ps | Flip-flops | Area µm² |
|---|---:|---:|---:|---:|---:|---:|
| btb | 757.5388 | 694.6058 | 757.5388 | 757.5388 | 26,526 | 23,721.38 |
| btbif | 653.4343 | 694.6062 | 694.6062 | 694.6062 | 26,530 | 23,724.84 |

In btb, `fWord_0_inst[4] → pc[16]` takes 60.5487 ps clock-to-Q,
676.8924 ps combinational and 20.0977 ps setup. In btbif the worst path
is `pc[2] → indirect_tag_1[0]` with 57.3042 + 618.5972 + 18.7051 ps.
This includes 193.3061 ps of buffers, 16 levels and maximum fanout 10.
The overrun against 666.667 ps fell from 90.87 to 27.94 ps. Moving the
type check bought time until the table read became limiting.

## Hardware result on the same programs

Each configuration passed the three sbt tests, lint, 40 architectural
ELFs at each of two memory settings against Spike and four additional
ELFs at each setting. All 43 workload runs matched the original image,
mailbox, count and seven-word retirement stream. The two hardware
placements produced byte-identical `runs.csv` files, SHA-256
`04918aa2895f1cd389f5ae548c4d5dbe28670e11ed83ed492db8e709b4fb5c3a`.
Here the cold replay also predicted the actual hit and stale-hit counts
on **each** image. The replay policy alone does not guarantee this.

| Inputs | Core | Cycles | Total IPC | GM IPC | Redirects/kI | Estimated ms | Speedup |
|---|---|---:|---:|---:|---:|---:|---:|
| Original 22 | Sustained | 486,878,624 | 0.4864 | 0.4815 | 63.570 | 320.543 | 1.000 |
| Original 22 | btb | 471,689,718 | 0.5020 | 0.5021 | 58.525 | 357.323 | 0.897 |
| Original 22 | btbif | 471,689,718 | 0.5020 | 0.5021 | 58.525 | 327.639 | 0.978 |
| O3 21 | Sustained | 479,467,489 | 0.4851 | 0.4703 | 63.883 | 315.664 | 1.000 |
| O3 21 | btb | 469,477,803 | 0.4954 | 0.4877 | 60.630 | 355.648 | 0.888 |
| O3 21 | btbif | 469,477,803 | 0.4954 | 0.4877 | 60.630 | 326.102 | 0.968 |

The original 22 retire 236,802,283 instructions including the RV32I
DSP image. The separate O3 set retires 232,590,208 and excludes that
binary-only image. For the same 21 at O1, the three times are 320.537,
357.317 and 327.633 ms. All time ratios compare identical builds.

On the original set both BTBs eliminate 1,194,686 indirect redirects.
They leave all 12,185,806 conditional misses in place. Of 470,595 hits
on `cubic`, only 1,844 deliver the right target. On `matmult-int`,
377,596 of 377,692 are right. Many calls can share one return PC.
Moving the type check into IF helps nine of 22 programs beat Sustained,
up from two. The suite still costs 2.21% more time, and the O3 set
costs 3.31% more. Retain both implementations for teaching and test
return context separately before paying for a larger target array.

## Reproduce

Use [the control replay](RETIREMENT.md#reproduce) and the same toolchain.
`CONTROLS` points to its directory with `suite.csv` and `timing.csv`.
Set `ILP` to the book's `Latex/chapter19/ilp` directory and `IMAGES` to
the completed public replay workspace with `BUILD/PROGRAM/code.bin`
and `BUILD/PROGRAM/retire.raw`. An archived `BUILD/PROGRAM.bin` is also
accepted after the same SHA-256 check. Use a fresh absolute `W`. Allow
one temporary 28-byte record per retirement and concurrent job.
The profiler checks 64 streams including the additional 21 unroll
experiments. The RTL comparison uses 22 originals and 21 matched O3 only.

```bash
set -euo pipefail
export W ILP IMAGES CONTROLS LC_ALL=C
study="$PWD/tests/sim/issue_study"
pd="$PWD/physical_design/asap7"
project="$PWD/rtl/DeepNyte/rv32i"
export ASAP7_OUT="$W/mapped"
mkdir -p "$W/tmp"
export TMPDIR="$W/tmp"
python3 - <<'PY'
import csv, os
from pathlib import Path
replay = Path(os.environ["IMAGES"])
with (Path(os.environ["ILP"])/"observations.csv").open() as f, \
     (Path(os.environ["W"])/"manifest.csv").open("w", newline="") as dest:
    w = csv.writer(dest)
    w.writerow(("build", "program", "path"))
    for r in csv.DictReader(f):
        b, n = r["build"], r["program"]
        w.writerow((b, n, replay/b/n/"retire.raw"))
PY
g++ -std=c++17 -O3 -Wall -Wextra -Werror "$study/btb_profile.cpp" -o "$W/profile-bin"
python3 "$study/test_btb_profile.py" -v
python3 "$study/btb_profile.py" --reference "$ILP/observations.csv" \
  --manifest "$W/manifest.csv" --binary "$W/profile-bin" --out "$W/profile"
python3 "$study/btb_summary.py" "$W/profile"
for name in btb btbif; do
  bash tests/sim/check_window.sh "$name"
  python3 "$study/retirement.py" --images "$IMAGES" --reference "$ILP/observations.csv" \
    --sim "$PWD/tests/sim/build/${name}_sim" --out "$W/$name" --jobs 4
  "$pd/map.sh" "$name" RiscvSpeculative "$project/generated/$name"
  "$pd/sta.sh" "$ASAP7_OUT/$name"
  python3 "$pd/budget.py" "$ASAP7_OUT/$name" "$W/budgets/$name"
done
python3 "$study/test_target_report.py" -v
python3 "$study/target_report.py" --work "$W" --reference "$ILP/observations.csv" \
  --mapped "$ASAP7_OUT" --budgets "$W/budgets" --liberty "$ASAP7_LIB" \
  --lef "$LEF" --controls "$CONTROLS" --out "$W/results"
```

The report checks the same complete retirement hash, image hash, count,
taken count and result for each build. It also requires every recorded
counter to agree between the two placements of the type check. With
`--timing-only` it checks just the maps, clocks, SDC and stage budgets.
Compare program times within a build using cycles times mapped R2R ps
divided by 10⁹ for milliseconds. Speedup uses Sustained on that same
work. Total IPC divides sums. Geometric mean IPC weights each program
equally.
