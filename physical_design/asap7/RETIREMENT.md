# Retiring consecutive four-instruction rows on DeepNyte

A four-wide retirement port can be idle even when the next four results
are ready. Start with the [D7 control](https://github.com/Ypologist/KryptoNyte/tree/cf96c53c486a8f6eac3fd42c0d21c43dc986346a).
The changes below are separate settings on top of `a370ba8`. All three
settings use one RV32I hart, four integer issue lanes, eight four-slot
ROB rows, the D7 predictor, 12 stages through the retirement snapshot
and one ordered memory port. Both fusion settings are off.

## Reproduce the ceiling

Rotate the destinations of `addi rd,x0,imm` through x1 to x31. Use
immediates 1 to 2047 cyclically. Finish with three mailbox instructions.
The simulator counts cycles from reset release through the mailbox
store. The first two rows issue in cycles 7 and 8. Each digit below is
an actual number of retired ISA instructions on that edge, including
zero. The first row starts at 0x80000000, with 16 bytes per full row.

```text
cycle       13 14 15 16 17 18 19 20 21 22 23 24
drain        4  0  4  0  4  0  4  0  4  0  4  0
stream       4  4  4  4  4  4  4  0  0  0  0  4
sustained    4  4  4  4  4  4  4  4  4  4  4  4
```

At cycle 13 D7 consumes row A and samples A again before the edge.
It discards that copy at 14 while sampling B. At 15 it can retire B.
Simply allowing the stale copy to commit would repeat architectural
writes and could repeat a store.

## Two revisions of the same experiment

The changes are in [RiscvSpeculative.scala](../../rtl/SpecuNyte/rv32i/src/main/scala/scabook/riscv/RiscvSpeculative.scala)
and [GenerateDeep.scala](../../rtl/DeepNyte/rv32i/src/main/scala/scabook/riscv/GenerateDeep.scala).
The brackets in the diagram denote existing registers.

```text
drain      head                   -> [data, prefix] -> accept -> pop -> discard one sample
stream     pop ? head+1 : head    -> [data, prefix] -> accept -> pop -> select next address
sustained  promised ? head+1:head -> [data, prefix, promised] -> accept -> pop
                                            |          |
                                            |          +--> permit full-row exchange
                                            +--> ordinary commit and ordered memory checks
```

1. [Select on actual pop](https://github.com/Ypologist/KryptoNyte/commit/374a3d7972766e455519f47f6425d3ec77c4b501).
   In `stream`, `sampleRow` addresses the payload, training classification,
   live and complete masks and prefix stops together. An incomplete
   instruction blocks itself and the suffix. A terminal instruction
   (memory, redirect or exception) blocks the suffix. Subtract accepted
   lanes only on a repeat read of the same row. On a last-lane branch miss
   a successor may have been sampled. Mask it during cleanup and reject
   the stale cleanup read as well. This cut the gap but fed the current
   recovery and acceptance decision back into a large row read.
   With 64 names it also ran out of free destinations for 4,680 cycles
   in the longer independent run. Retain it as the diagnostic control.
2. [Register a guaranteed pop](https://github.com/Ypologist/KryptoNyte/commit/86c8452e7a8974bb85bda9ba81fef67b3a7ece14).
   For `sustained`, `plainRow` requires a nonempty live set whose members
   are all complete and none terminal. Register this fact as `promised`
   alongside the snapshot outside cleanup. Only this bit selects the
   successor early. A pop without this guarantee uses the original discard.
   The real accepts still remove live bits and release names. A load,
   blocked store, late memory error, redirect or exception cannot
   promise a pop. This assumes D7's always-accepting retirement sink.
   An external commit-ready signal would require a different guarantee.

   At full occupancy `head == tail`. Permit `push` only if the old head
   is guaranteed to pop. The queue can then write the incoming tail on
   the same edge. The old result already resides in the snapshot. The
   next count stays full. `nextFull` and `nextPromise` predict the next
   registered front-end enable. Assertions check the promised pop, live
   lane coverage, absence of pending grants on reuse and agreement with
   the actual capacity check. A new row acquires only its own live and
   pending mask.

   A writer reserves a physical name at cycle 3. Its predecessor becomes
   reusable at 15 after commitment at 13 and a registered return.
   Four writers per cycle over that interval need 48 spare names.
   `DeepWindow.sustained` uses 32 + 48 = 80 and seven-bit tags. The ROB
   still has 32 slots. This step changes both the capacity policy and the
   snapshot logic, so its speedup cannot be assigned to either alone.

[Final elaboration and wrap tests](https://github.com/Ypologist/KryptoNyte/commit/6df4823b5e617419c486133f11a2b54d24c67b38)
keep the legacy expression on the old path. Every generated SV input
for D7, F1, F2 and indexed D7 matched its previous digest. Both new
options also reproduced their measured input hashes. No generated HDL
belongs in the source tree.

## Latency and peak throughput

| Design | Cycles for 4,096 | Cycles for 32,768 | Longest four-wide streak | Incremental IPC | Long run µs | 64 RAW cycles | RAW ns |
|---|---:|---:|---:|---:|---:|---:|---:|
| drain | 2,062 | 16,398 | 1 | 2.000 | 10.766 | 267 | 175.30 |
| stream | 1,625 | 12,889 | 7 | 2.545 | 9.928 | 266 | 204.89 |
| sustained | 1,041 | 8,209 | 8,192 | 4.000 | 5.405 | 266 | 175.12 |

Divide 28,672 additional ADDIs by the cycle difference. This removes
the common start and stop cost. The streak includes every edge in the
body. The serial control increments x1 using the preceding x1 each time.
The controls check every PC, instruction, destination, value, store
address, mask and data. The clock conversion below applies to each row.

### A partial row with a blocked store

The Spike-checked [speculation fixture](../../rtl/SpecuNyte/rv32i/src/test/resources/speculation.S)
provides a second trace. Read `target/<mode>/speculation.6.exec` under
the DeepNyte project. The store at 0x80000010 and load at 0x80000014
issue together at cycle 15. The store waits on cycles 21 through 26,
then handshakes exactly once at 27. The forwarded load retires at 29
with no second port request. Its consumer issues at 31. The branch and
NOP that finish the row retire at 37 in every mode.

| Mode | Row at 0x80000020 | Row at 0x80000030 | Branch at 0x80000040 | Cleanup |
|---|---:|---:|---:|---:|
| drain | 39 | 41 | 43 | 44 |
| stream | 38 | 39 | 40 | 41 |
| sustained | 38 | 39 | 40 | 41 |

The row containing the store becomes eligible for exchange only after
the terminal operations have left its live set. The first taken loop
branch redirects at the retirement boundary and no younger slot
retires on that edge. The report checks the ordered prefix, the port
events, the redirect and all intervening cycles against the trace.

## Measured cycle counts and mapped clock estimates

Use the same public ASAP7 RVT TT Liberty and LEF, 0.70 V, 25 °C,
Yosys flattening, ABC mapping and OpenSTA checks as [the indexed
study](INDEXED.md). The ideal clock constraint is 1,000 ps with zero
I/O delay, 50 ps input transitions and 2 fF output loads. The register
period equals 1,000 ps minus register-to-register setup slack. It includes
clock-to-Q and setup. All paths also consider the interface, including
observation pins. Keep the 666.667 ps engineering target separate from
the mapping constraint. No clock tree, routed parasitics or SRAM macros
are modeled. The register file and completion storage map to logic and
flops. Areas are summed library cell footprints.

| Mode | R2R ps | R2R MHz | All ps | All MHz | Input ps | Output ps | Cells | Flops | µm² |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| drain | 656.5394 | 1523.14 | 656.6404 | 1522.90 | 562.9098 | 656.6404 | 209,873 | 22,917 | 19,778.34 |
| stream | 770.2801 | 1298.23 | 770.2801 | 1298.23 | 708.2313 | 689.6987 | 209,860 | 22,914 | 19,775.42 |
| sustained | 658.3630 | 1518.92 | 658.3630 | 1518.92 | 561.4588 | 631.7642 | 230,078 | 23,963 | 21,395.98 |

| Worst path to capture family, ps | drain | stream | sustained |
|---|---:|---:|---:|
| Snapshot data | 401.86 | 739.98 | 504.78 |
| Snapshot eligibility | 406.09 | 770.28 | 461.03 |
| Registered promise | — | — | 496.08 |
| Dispatch queue | 470.63 | 470.63 | 610.87 |
| Issue grant | 656.54 | 584.70 | 619.27 |
| Completion storage | 632.93 | 632.80 | 658.36 |
| Committed names | 556.33 | 556.72 | 521.63 |

The critical path moves from pending bit to issue payload (10 levels)
to `recovering` → `done_3` (20), then from result data bit 3 to
completion bank 2, row 1, bit 26 (17). All three critical paths have
a maximum mapped cell fanout of 10. Their clock-to-Q / logic / setup
budgets in ps are 45.17 / 590.48 / 20.89, 53.98 / 694.23 / 22.07 and
55.96 / 583.70 / 18.71. The last design costs 8.18% more area than D7.
Delays are mapped estimates. The detailed per-family paths and fanouts
are regenerated in `stages.csv`.

## From peak retirements to useful work

Use unchanged RV32I/ILP32 binaries from the compiler study. The 22-image
set comprises Dhrystone 2.1, CoreMark 1.0, all 19 Embench-IoT 1.0 programs
and the original FIR/dot image. The latter is binary-only here. Use the
same 21 source builds for the Clang 21.1.8 `-O1` / `-O3` pair. There
are 236,802,283 original retirements, 236,795,772 on paired O1 and
232,590,208 on O3. Within each build, all 43 image hashes, complete
28-byte retirement stream hashes, counts and mailbox values matched the
previous D7 study for **each** new mode. That reference was checked
against a one-wide core, a software interpreter and Spike's results
and instruction counts. The ordinary and observer runs on all 22
original images had byte-identical simulator logs.

| Mode | Build | Images | RTL cycles | Total IPC | GM IPC | Estimated ms | Speedup |
|---|---|---:|---:|---:|---:|---:|---:|
| drain | Original | 22 | 495,877,773 | 0.4775 | 0.4641 | 325.563 | 1.000 |
| stream | Original | 22 | 485,433,967 | 0.4878 | 0.4853 | 373.920 | 0.871 |
| sustained | Original | 22 | 486,878,624 | 0.4864 | 0.4815 | 320.543 | 1.016 |
| drain | O1 | 21 | 495,868,669 | 0.4775 | 0.4547 | 325.557 | 1.000 |
| stream | O1 | 21 | 485,424,964 | 0.4878 | 0.4762 | 373.913 | 0.871 |
| sustained | O1 | 21 | 486,869,603 | 0.4864 | 0.4723 | 320.537 | 1.016 |
| drain | O3 | 21 | 487,977,801 | 0.4766 | 0.4529 | 320.377 | 1.000 |
| stream | O3 | 21 | 478,040,743 | 0.4865 | 0.4743 | 368.225 | 0.870 |
| sustained | O3 | 21 | 479,467,489 | 0.4851 | 0.4703 | 315.664 | 1.015 |

Total IPC divides summed retirements by summed cycles. GM IPC gives
each program equal weight. Milliseconds are summed cycles times that
design's R2R period in picoseconds divided by a billion. Speedup divides
D7 time by candidate time on the same images. All 22 original programs
finish sooner on `sustained` at the estimated clocks. All take longer
on `stream`, even though it uses the fewest cycles overall.

### Where the saved cycles went

Classify each cycle by the first applicable row below. The observer
looks at the oldest live instruction and the pre-edge completion state.
Full-queue and issue counters overlap these states, so count them separately.

| Cycle classification | drain | sustained | Change |
|---|---:|---:|---:|
| Some retirement | 128,371,261 | 138,242,631 | +9,871,370 |
| Recovering after a redirect | 195,696,397 | 195,696,397 | 0 |
| Discarding a snapshot | 63,373,227 | 2,962,472 | −60,410,755 |
| No live head | 88 | 88 | 0 |
| Oldest still pending issue | 5,284,999 | 5,284,999 | 0 |
| Issued, incomplete | 54,656,430 | 78,856,851 | +24,200,421 |
| Complete, waiting for snapshot | 48,495,371 | 65,835,186 | +17,339,815 |
| Total | 495,877,773 | 486,878,624 | −8,999,149 |

There were 60,410,755 promised pops and 42,280,525 simultaneous
full-row exchanges. Looking earlier often finds an incomplete result
or a short prefix. The extra nonempty retirement cycles are all partial
groups. Four-instruction groups fell from 13,894,124 to 7,118,616.
The net saving is 8,999,149 cycles. The period increased 0.28%, leaving
a 1.54% time reduction for 8.18% more mapped area.

No physical-name stalls remain on these runs. Giving cleanup priority,
a full ROB alone blocked the front end in 25.86% of cycles. Four or more
eligible instructions were available in 11.10% of cycles, but four grants
occurred in only 2.68%. The largest empty interval is still 15,053,569
redirects at 13 cycles each, now 40.19% of all cycles. A useful next
experiment would isolate conditional prediction or earlier recovery
with oldest-fault priority and ordered stores. Neither change is part of
this retirement experiment.

## Reproduce

Use the [same tool and mapped flow prerequisites](FUSION.md#repeat-the-comparison).
Use the [Chapter 19 compiler study at b98d10a](https://github.com/glossner/Structured_Computer_Architecture/tree/b98d10a2a72a245fc4b8a1fb8aaf404d5dd3b340/Latex/chapter19/ilp)
for the images and frozen retirement digests. Set `ILP` to that directory,
`IMAGES` to its completed replay workspace containing `o1/` and `o3/`,
and `W` to a new scratch path. Use absolute paths. Leave room for three
mapped designs and one temporary 28-byte record per retired instruction
per concurrent run. An idle observer reuses Verilator 5.032 internal names.
The measurement and controls use the normal simulator executable.

```bash
set -euo pipefail
export LC_ALL=C ILP IMAGES W
export ASAP7_OUT="$W/mapped"
sim="$PWD/tests/sim"
study="$sim/issue_study"
pd="$PWD/physical_design/asap7"
project="$PWD/rtl/DeepNyte/rv32i"
mkdir -p "$W/tmp"
export TMPDIR="$W/tmp"
(cd "$project" && sbt test)
for name in drain stream sustained; do
  bash tests/sim/check_window.sh "$name"
  "$pd/map.sh" "$name" RiscvSpeculative "$project/generated/$name"
  "$pd/sta.sh" "$ASAP7_OUT/$name"
  python3 "$pd/budget.py" "$ASAP7_OUT/$name" "$W/budgets/$name"
done
python3 "$study/retirement_sanity.py" --out "$W/sanity"
bash "$study/retirement_probe.sh"
python3 "$study/test_retirement.py" -v
common=(--reference "$ILP/observations.csv" --images "$IMAGES" --jobs 4)
for name in stream sustained; do
  python3 "$study/retirement.py" "${common[@]}" \
    --sim "$sim/build/${name}_sim" --out "$W/$name"
done
python3 "$study/retirement.py" "${common[@]}" --probe-o1 \
  --sim "$W/bin/probe" --out "$W/observed"
python3 "$study/retirement_report.py" --work "$W" \
  --reference "$ILP/observations.csv" --mapped "$ASAP7_OUT" \
  --budgets "$W/budgets" --liberty "$ASAP7_LIB" --lef "$LEF" \
  --out "$W/retirement"
```

The reference is the previous complete D7 study with the exact original
images. To recheck those ordinary D7 counters as well, repeat the suite
command with `name=drain`. For the published comparison, re-use the
archived D7 mapping after checking every input RTL digest. The other two
mappings are new. `--timing-only` on the report regenerates the two
timing tables, controls, the first 33 cycles of each long example and
the blocked-store example in `memory.csv`.
`--probe-o1` requires the observer built by the script above. It links
the original Verilator model objects, widens the host's scoreboard
lookup to 80 bits, and counts guaranteed and actual full-row exchanges.
The report compares every uninstrumented counter and digest against the
observed run before classifying any retirement gap.

The gate for each configuration includes Chisel tests, Verilator lint,
40 architectural ELF signatures and retirement traces against Spike
with immediate response, all 40 again with variable waits up to six
cycles, and the four directed ELF fixtures at both settings. Directed
checks include WAW reuse, RAW wakeup, wraparound, a blocked store,
store-to-load forwarding, branch recovery and a late port error in
each lane. A trap reports the fault PC, cause and value with only the
older prefix committed. No younger memory handshake is legal. The
educational stop interface has no privileged handler or asynchronous
interrupt contract. These runs cover RV32I cases in the harness.
