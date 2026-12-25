# What limits these RV32I cores?

The largest measured IPC and the shortest predicted execution time belong to
different designs. In this fixed ASAP7 mapping, the fourth in-order lane gains
1.64% IPC over three lanes while increasing the setup period by 15.47% and
mapped cell area by 33.89%. The three-lane design leads the pre-layout
rate comparison. The four-lane design leads at a common clock.

## What the historical experiments measured

The original [textbook](https://github.com/glossner/Structured_Computer_Architecture/tree/3f1a54d34e41f80f613398598d867fb327ad218d/Latex)
describes ASAP7 7.5-track RVT at 0.70 V, 25 °C TT with 2 fF on primary
outputs. Its Chapter 15 adders and the Chapter 19 stage budgets answer
different questions. The older recipes ran `synth -flatten` including a
generic ABC pass, then `dfflibmap` for sequential designs and library ABC
with a constraint file. They extracted the ABC combinational delay and
reported an inverse period. A cell-count fallback could also substitute
for missing statistics. The precise original Yosys binary, driver file,
clock and I/O constraints, endpoint reports and placed databases could
not be established from the textbook. Exact historical reproduction
remains unverified.

The independent replay uses the revisions in
[the instructions](README.md), the reconstructed historical core library,
a BUFx2 driver and 2 fF. This comparison uses the older ABC recipe only.

| 32-bit adder | Earlier cells | Replay cells | Earlier µm² | Replay µm² | Earlier ps | Replay ps |
|---|---:|---:|---:|---:|---:|---:|
| Ripple carry | 106 | 102 | 13.91 | 12.99 | 1,045.43 | 1,017.01 |
| Carry lookahead | 122 | 147 | 12.98 | 14.41 | 987.99 | 897.24 |
| Brent–Kung | 144 | 154 | 14.83 | 17.36 | 836.25 | 649.99 |
| Kogge–Stone | 190 | 203 | 17.48 | 17.90 | 712.57 | 703.81 |
| Carry select | 190 | 188 | 18.01 | 17.85 | 519.83 | 541.44 |

The replay gives 1,730.70 ps of ABC delay for the forwarded scalar core.
Sequential setup requires a separate analysis. The older Chapter 19 baseline
used 9,730/11,584 cells with 1,023/1,434 flops for fetch/execute and the
four-stage core without bypass. Its model assumes a 500 ps SRAM and 55 ps
sequential overhead (25 clock-to-Q, 15 setup and 15 skew). Even adding all
55 ps to the printed 1,046 ps ALU and 120 ps branch delays leaves 142 ps
unexplained in the 1,363 ps execute budget. A separate 600 ps stage budget
leaves only 15 ps above a quoted 585 ps adder and mux path. Neither budget
establishes a timing-closed processor. Differences in adder choice, memory,
RTL revision and optimization make direct scaling of those numbers unsafe.

The prior width, window and recovery estimates in this repository are
**Nangate45 controls**. They used typical 45 nm cells at 1.10 V and 25 °C,
`BUF_X1`, 5 fF, 10 ns, 50 ps input slew and zero external delays. The
published measurements and scripts for those runs are unchanged. Compare
implementations within the same library, mapper and implementation stage.

## Matched ASAP7 mapped STA

Each run starts with flattened generated hardware, generic ABC disabled,
flop mapping and a fixed ABC sequence using `BUFx2_ASAP7_75t_R` and 2 fF.
This isolates the technology and endpoint comparison from the historical
ABC recipe. The NLDM units are ps and fF. OpenSTA uses a 1,000 ps test
clock, 50 ps data input slew including reset, zero input and output delays,
2 fF per output, an ideal clock, no uncertainty, no false paths and no wire RC.
Clock-to-Q and setup come from Liberty. No extra 55 ps is added.
Internal arrays including register files, completion records and predictors
are gates and flops. Both memory interfaces stop at primary ports.
No 500 ps SRAM, system interconnect or macro access time is included.

The table counts physical library instances, excluding Yosys scope metadata.
Flops are a subset. Cell area agrees with the Yosys total and with the sum
of width × height in the 1× LEF. All 126 library areas passed the LEF check.
The two mapping passes produced identical netlists for each design.
Two STA runs agreed on all four path classes, overall and register minimum
checks, and memory outputs. The 160,714 distinct register labels across
the runs were checked using 5,683,128 cell pin connections. No active
half/full-adder instance used the ten output-origin arcs flagged by STA.
The SIMPLE header defaults to 4,000 ps max transition versus 320 ps in
the original INVBUF and SEQ headers. Individual pin limits still apply.
An additional 320 ps limit on the mapped designs found no violations.

Reg and All are estimated periods in ps, each computed as 1,000 minus
worst setup slack. All includes constrained I/O and observation pins.
The frequency proxy in MHz is 1,000,000 divided by the unrounded All
period. **All 18 missed the 1,000 ps setup target.** The rate in million
instructions/s multiplies the frequency proxy by the geometric mean of
22 measured RTL IPCs. All 13 benchmarked configurations have matching
reference results, retirement counts (236,802,283 per design) and ordered
retirement digests per image. No program, software multiply routine or
memory behavior was changed. Dashes mark missing full-suite IPCs.

| Build | Cells | Flops | µm² | Reg ps | All ps | MHz | IPC | M inst/s |
|---|---:|---:|---:|---:|---:|---:|---:|---:|
| fe | 12,162 | 1,023 | 1,037 | 1,327 | 1,530 | 653.5 | — | — |
| nofwd | 14,929 | 1,500 | 1,339 | 1,418 | 1,418 | 705.3 | — | — |
| pipe | 15,312 | 1,500 | 1,360 | 1,860 | 1,860 | 537.5 | — | — |
| btfn | 26,667 | 3,388 | 2,626 | 1,973 | 1,973 | 506.9 | — | — |
| gshare | 31,309 | 3,924 | 3,064 | 1,895 | 1,895 | 527.7 | — | — |
| issue1 | 15,983 | 1,508 | 1,408 | 1,734 | 1,734 | 576.8 | 0.7482 | 431.5 |
| issue2 | 30,480 | 1,886 | 2,480 | 2,003 | 2,003 | 499.1 | 0.9594 | 478.9 |
| issue3 | 45,911 | 2,262 | 3,609 | 1,970 | 1,970 | 507.6 | 1.0263 | 520.9 |
| issue4 | 62,692 | 2,638 | 4,833 | 2,275 | 2,275 | 439.6 | 1.0431 | 458.5 |
| reorder | 26,742 | 2,515 | 2,383 | 2,401 | 2,401 | 416.4 | 0.7858 | 327.2 |
| specu | 110,993 | 10,600 | 9,925 | 1,629 | 1,629 | 613.9 | 0.5951 | 365.4 |
| pair32 | 179,070 | 17,745 | 16,103 | 1,575 | 1,857 | 538.5 | 0.6030 | 324.7 |
| quad32 | 234,155 | 19,483 | 20,277 | 2,765 | 3,071 | 325.7 | 0.6408 | 208.7 |
| quad64 | 402,418 | 34,416 | 34,879 | 3,792 | 4,117 | 242.9 | 0.6432 | 156.2 |
| deep | 262,869 | 22,194 | 22,699 | 1,564 | 1,564 | 639.4 | 0.5844 | 373.7 |
| unified | 132,142 | 10,606 | 11,186 | 1,582 | 1,582 | 632.1 | 0.6045 | 382.1 |
| early | 122,594 | 11,760 | 11,068 | 2,969 | 2,969 | 336.8 | 0.6469 | 217.9 |
| combined | 142,135 | 11,766 | 12,188 | 3,116 | 3,116 | 320.9 | 0.6586 | 211.4 |

The fetch/execute `report_clock_min_period` summary returned 0 and infinity.
Explicit paths give 1,326.569 ps from a register-file bit to PC bit 31 and
1,530.296 ps from instruction input bit 23 to PC bit 31. In the forwarded
pipeline, the PC-to-instruction path arrives at 1,840.270 ps and needs
20.097 ps setup. The width designs chiefly expose exception or load
control feeding decode or fetch. ReorderNyte exposes the head pointer
to an operand in the queue.

For the speculative designs the following values are worst internal setup
periods in ps by **destination**, selected by register-name patterns in
`registers.py`. The groups overlap in function and do not add. Issue/read
includes grants captured in the operand stage. Writeback includes physical
registers and completion state.

| Build | Control | Rename | Issue/read | Writeback | Worst internal path |
|---|---:|---:|---:|---:|---|
| specu | 1,280 | 1,455 | 1,098 | 1,629 | completion address → physical register |
| pair32 | 1,513 | 1,575 | 1,210 | 1,531 | free bitmap → speculative map |
| quad32 | 1,710 | 2,765 | 1,443 | 2,556 | free bitmap → speculative map |
| quad64 | 1,932 | 3,792 | 1,378 | 3,585 | free bitmap → speculative map |
| deep | 1,321 | 1,329 | 1,258 | 1,564 | head → physical register |
| unified | 1,279 | 1,309 | 1,582 | 1,474 | source tag → preceding store in read stage |
| early | 2,557 | 2,519 | 2,520 | 2,969 | execute instruction → physical register |
| combined | 2,585 | 2,747 | 2,881 | 3,116 | execute instruction → physical register |

For `pair32`, `quad32` and `quad64` the full path ends at
`events_allocated[2]`. Even perfect observation logic would leave a
2,765 ps register path in `quad32`. Relative to `quad32`, `deep`
reduces internal setup period by 43.44% at the cost of 11.95% more
cell area and 8.80% lower measured IPC. Counting every port, the
mapped throughput proxy improves by 79.06%. The physical experiment
below tests how much of that advantage survives.

## What survives global routing?

The 12 physical trials use the [same platform and procedure](README.md).
Placed, CTS and Global are full-interface periods in ps. Clocks propagate
from CTS. Reg is the corresponding internal period at global routing.
The two hold columns show worst minimum slack for all paths and for
register paths alone. Area is the tool's design area after physical
buffering, in µm². Viol counts reported max-slew and max-capacitance
violations at global routing. The rate proxy uses the Global period.

| Build | Placed | CTS | Global | Reg | Hold ps | Reg hold ps | Area | Viol | M inst/s |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| pipe | 2,938 | 2,981 | 3,155 | 3,155 | −4.1 | +51.0 | 1,432 | 30 | — |
| issue1 | 2,855 | 2,952 | 3,129 | 3,129 | −3.2 | +57.5 | 1,488 | 40 | 239.1 |
| issue2 | 3,235 | 3,297 | 3,526 | 3,526 | −7.9 | +66.7 | 2,627 | 110 | 272.1 |
| issue3 | 3,389 | 3,404 | 3,585 | 3,585 | −9.4 | +67.8 | 3,910 | 170 | 286.3 |
| issue4 | 3,759 | 3,781 | 4,028 | 4,028 | −5.0 | +67.6 | 5,258 | 346 | 259.0 |
| reorder | 3,928 | 3,941 | 4,197 | 4,197 | −5.1 | +74.6 | 2,509 | 45 | 187.2 |
| specu | 3,636 | 3,657 | 3,790 | 3,790 | −16.7 | +54.1 | 10,518 | 367 | 157.0 |
| unified | 3,289 | 3,317 | 3,478 | 3,478 | −16.8 | +56.8 | 11,956 | 395 | 173.8 |
| early | 4,992 | 5,002 | 5,313 | 5,313 | −22.1 | +54.0 | 11,721 | 427 | 121.8 |
| combined | 5,413 | 5,430 | 5,744 | 5,744 | −11.4 | +56.8 | 12,946 | 346 | 114.7 |
| quad32 | 4,077 | 4,339 | 4,585 | 4,231 | −13.6 | +53.8 | 22,143 | 1,229 | 139.8 |
| deep | 3,813 | 3,813 | 3,912 | 3,912 | −16.9 | +52.1 | 24,965 | 891 | 149.4 |

Global routing finished without overflow. The estimates still show setup
failures and electrical violations. For example, `quad32` reports 1,228 slew
and one capacitance failure, including 565.83 ps against a 320 ps slew limit.
`deep` reports 886 slew and five capacitance failures. All worst hold
paths launch at external ports. The ideal, zero-delay input assumption
lets data change at the root edge while the local clock arrives later.
The propagated clock matters for setup at the boundary too. The
`quad32` counter launches with 340.237 ps insertion delay and uses an
external reference with 0 ps insertion delay.

The internally limiting `quad32` path has moved from free-list selection
to completion-address feedback into trap-value state. Using the full
interface gives `deep` an estimated 6.9% rate advantage. The register
periods alone give 151.5 M inst/s for `quad32` and 149.4 for `deep`, a
1.4% disadvantage for `deep`. Endpoint selection can reverse this
conclusion. A 79% mapped gain is a poor forecast for this design.

Three in-order lanes still lead at global routing. The slowest internal
path at each width propagates a memory-stage fault cause to decode.
The best two-wide speculative estimate remains `unified`. It gains
1.57% measured IPC over `specu` and its estimated global period falls
from 3,790 to 3,478 ps. Execute recovery alone gains 8.70% IPC, yet
the estimated period grows to 5,313 ps. Combining both gains 10.67%
IPC but extends the estimated period to 5,744 ps.

Replaying global routing from each CTS database reproduced the guides
byte for byte and the setup and hold slack pairs for all 12 designs.
For a closer look at the two controlled comparisons, repeating the
register-group queries at this stage gave the following periods in ps.

| Build | Control | Rename | Issue/read | Writeback |
|---|---:|---:|---:|---:|
| specu | 2,837 | 2,727 | 2,436 | 3,790 |
| unified | 2,913 | 2,803 | 3,478 | 3,392 |
| early | 4,368 | 4,499 | 4,273 | 5,313 |
| combined | 4,705 | 4,905 | 5,169 | 5,744 |
| quad32 | 4,217 | 4,101 | 3,183 | 4,227 |
| deep | 3,608 | 3,139 | 3,206 | 3,912 |

The issue/read path in `unified` has become limiting, even though its
overall period improved relative to the banked machine. The register
subsets exclude some destinations, such as `trap_tval`. Looking only
at rename would overstate the benefit of the deeper pipeline.

## Detailed routing and extraction

Two designs continue through TritonRoute, OpenRCX and a separate
OpenROAD database and SPEF reload. OpenRCX uses extraction model 0
and the public platform rules. The SPEF declares ns, pF and Ω.
OpenSTA converts these to the Liberty units. Each design retains the
same artificial 1,000 ps test period. Hold includes primary inputs.
TNS is the sum of negative setup slacks in ps.

| Build | Extracted nets | Period ps | Setup slack ps | Setup TNS ps | Hold ps | Reg hold ps | Slew violations |
|---|---:|---:|---:|---:|---:|---:|---:|
| pipe | 15,887 | 2,921.733 | −1,921.733 | −715,242.812 | +5.468 | +45.911 | 10 |
| issue2 | 31,636 | 3,405.363 | −2,405.363 | −813,366.375 | +0.276 | +63.846 | 244 |

Both layouts passed the placement, routed-net and power-grid connectivity
checks. Both router marker files were empty. Independent reloads reproduced
all four slack measurements for each design to the printed precision.
The annotation reports list 90 and 225 unannotated drivers respectively.
The scalar design has 28 unloaded tie outputs and 62 unused clock load
outputs. The two-slot design has 55 and 170. Checking every one against
the routed database found zero loads, zero missing active drivers and
zero partially annotated drivers.

In `pipe` the setup path goes from `ex_mem_pc[2]` to `if_id_inst[28]`.
The data arrives at 3,073.535 ps. The required time of 1,151.802 ps
includes the 1,000 ps clock, 142.670 ps capture clock insertion, 5.241 ps
clock reconvergence adjustment and the library's signed +3.891 ps setup
term. In `issue2` the path goes from `m_1_cause[3]` to `d_0_inst[8]`.
The 0.276 ps minimum margin there starts at reset and ends at a trap PC
bit. Both designs still fail setup and exceed 320 ps slew limits, reaching
330.05 ps and 410.11 ps. Timing near or beyond electrical limits requires
caution. These single-corner experiments establish neither timing closure
nor a sustainable system clock. They include no external memory paths,
extracted macro models, variation, signoff DRC, LVS or silicon evidence.

## Changes worth testing next

* Time a locally replicated memory-fault enable against the existing decode
  fanout. Keep suppression of every younger write and store intact.
* Register the allocation count at the observation boundary and rerun the
  same endpoint checks. Compare with a pipelined free-list scan and local
  select trees. Keep globally oldest selection and tie-breaking deterministic.
* For early branch recovery, test registering the oldest winning branch tag
  before local write suppression. Check age wrap, older traps, stale
  wakeups, forwarding and physical-name reuse. A fast PC redirect alone
  cannot protect the register file.
* Repair transition limits and specify realistic source/sink clock and
  memory delays before further frequency comparisons. A banked or macro
  register file changes access and port timing. Recheck architectural
  results and remeasure IPC for any change that adds a cycle.
