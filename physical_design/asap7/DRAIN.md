# DeepNyte feedback paths at a 666.667 ps budget

## A reproducible change record

All seven revisions are incremental changes to the public four-wide
DeepNyte comparison. The [scalar record](CYCLE.md) explains the shared
two-part execution unit and two other rejected designs. The same
[ASAP7 TT method](README.md) applies throughout. The 666.667 ps
register budget is a design question. The ideal clock stays at 1000 ps.
Subtract maximum setup slack from that one test period without adding
any exceptions. Use ps and fF, 0.70 V, 25 °C, 2 fF outputs, zero I/O
delays, 50 ps input transitions, standard-cell arrays and external
scratchpad. Timing and time are mapped estimates without clock tree
or wire RC. The simulators measure cycles and architectural events.

The changes below apply to `RiscvSpeculative` in
[rtl/SpecuNyte/rv32i/src/main/scala/scabook/riscv/RiscvSpeculative.scala](../../rtl/SpecuNyte/rv32i/src/main/scala/scabook/riscv/RiscvSpeculative.scala).
`Window.drain` selects the experimental implementation. The original
generator choices remain separate. See
[GenerateDeep.scala](../../rtl/DeepNyte/rv32i/src/main/scala/scabook/riscv/GenerateDeep.scala).
Every link below identifies the exact Chisel revision used to elaborate
that trial. Compare it with the preceding link. The nominal stages count
from fetch through completion read, with separate in-order commit.

~~~text
Base IF | ID | reserve | rename | dispatch | select | RR | EX | WB | snapshot | commit
D1   IF | ID | reserve | rename | dispatch | select | RR | X1 | X2 | WB | snapshot | commit
D2+  IF | ID | reserve | rename | dispatch | wake | select | RR | X1 | X2 | WB | plan | commit
                                                                     miss or trap -> cleanup
~~~

* [Base](https://github.com/Ypologist/KryptoNyte/commit/316de8dc7f69a0551566723750716d18170667b4)
  selects between two prefetched ROB rows. Computing the exact legal
  prefix, restoring names and suppressing speculative writes on one
  edge makes `head` drive multiple 1.0 to 1.14 ns paths.
* [D1](https://github.com/Ypologist/KryptoNyte/commit/dadf1b3e630bd9aa5847f9b0e6a8caae52f7ecb4)
  tests whether delaying cleanup removes that common dependency.
  Retire the accepted prefix, update `committed` and `used`, and latch
  `recovering`, `stopping` and `recoveryPc`. The cleanup cycle cannot
  accept another instruction or external memory operation. It restores
  `speculative` and `free` from the already committed state. Send
  `finishOp` and its valid through the extra ALU stage with the partial
  sums. The extra execution and cleanup each cost a redirect cycle.
  Queue payload capture falls to 675 ps, pending state to 952 ps.
  A store on the ordered port still
  influences a same-cycle completion write. Reject on suite time.
* [D2](https://github.com/Ypologist/KryptoNyte/commit/7f6034f455d97acdf4eacc44b45653f487546350)
  tests a narrower retirement dependency. Read one row, qualify
  `done` from the registered `terminal` bits and the complete prefix.
  End that prefix at its first memory instruction, exception or miss.
  Subtract previously accepted lanes and discard an old snapshot after
  `pop`. A partial acceptance must retain its row. A blocked store can
  supply a matching load from a held copy. Same-row forwarding still
  requires the nearest preceding store, identical address and sufficient
  bytes. Others wait for the ordered port. Registered `awake` separates
  the busy lookup from selection. Decode predicts from a stored packet
  and discards a sequential fetch on a predicted transfer. The extra
  scan, row-change bubble and redirect time dominate the saving in
  logic. D2 and D3 do not expose the number of memory operations waiting
  behind this prefix. Their zero `memConflict` counter cannot be used
  to infer the absence of contention.
* [D3](https://github.com/Ypologist/KryptoNyte/commit/427f3aa4f33d7edb68eae62e578ecb54a3d08e4a)
  attacks the 830 ps bank select and the growing dependency delay.
  Search above the rotating `suffix` and from row zero in parallel.
  Select one payload with a one-hot grant. The first
  [elaboration](https://github.com/Ypologist/KryptoNyte/commit/b10d40bfe3d4b66e4057fcd3f29cee8d381ae587)
  failed because the priority mask width was unknown. The measured
  revision sets `UInt(rows.W)`. No timing or performance is assigned
  to the failed elaboration. A fixed-latency ALU op now announces its
  tag in X1, two edges ahead of WB. Sample readiness in X2, grant in
  WB and read the file after the write. Compare every promised mask
  with the actual WB mask, canceling promises on cleanup. Loads never
  announce early. Even a forwarded value wakes its consumer only on
  accepted retirement, two clocks before the first grant. Sample the
  64-counter direction in IF, prioritize in ID. Branch target arithmetic
  remains the limit at 872 ps.
* [D4](https://github.com/Ypologist/KryptoNyte/commit/f1443d882fd20401eacfc4aebec93ce2621ec772)
  moves carry formation to IF. Fold PC, displacement and constant lane
  bias into a carry-save pair. Register byte candidates and resolve in ID.
  Assert the conventional target sum on each live lane. Update saturating
  counters locally at retirement. Return credits with old names one cycle
  later. Queue payload may change only in a spare tail row. A dispatch
  validates it. A trap consumes the terminal lane of the snapshot and
  blocks its suffix. Count a completed second memory op behind the first.
  PC capture falls to 620.391 ps. A masked predictor read maps to 15
  serial OR5x2 arcs and costs 1000.408 ps. Reject.
* [D5](https://github.com/Ypologist/KryptoNyte/commit/7912c983ac4da60d358908e67eab26ca48c31d93)
  expresses that same rotation as an indexed eight-by-eight lookup.
  Check the answer against `counters(addr(7,2))(1)`. Now `count`
  controls decode and rename through a heavily buffered hold signal.
  Registering another arithmetic result would leave this path intact.
* [D6](https://github.com/Ypologist/KryptoNyte/commit/7aea8786945cd7f4be7ac4f95a74a2cbc6702fb9)
  evaluates `nextFull`, `nextDispatch`, `nextDecode` and `shortage`
  before updating the pipeline enable `running`. Assert equality to
  the original stall equation every cycle. Move cancellation out of
  the completion payload mux. A killed WB may change unobservable
  payload bits, while `complete`, physical writes, wakeup, retirement
  and store authorization remain protected. Reuse requires a new
  completion before reading that row. No extra stage or stall is
  intended in this step.

* [D7](https://github.com/Ypologist/KryptoNyte/commit/c061ff3cc19930b46436ae3a0be64a81de33fd58)
  addresses the only remaining internal miss in D6. A generic retirement
  grant accounts for both memory errors and exceptions. A conditional
  branch cannot use the data port. Move branch classification and
  exception checking to the array-read side of the existing snapshot.
  The new `trainable` bit is inert until `active` and `done` authorize
  the same instruction. Keep counter training at commit. For each lane,
  assert equality to the original condition, even for a partial row,
  faulting target or invalidated snapshot. Keep D7 as the final design.

~~~text
D6   completion | bank -> cause + memory service -> accept -> update | counter
D7   completion -> branch and no exception | trainable & live prefix | counter
                                          ^ snapshot                 ^ commit
~~~

The actual path into the predictor and the remaining selection limit
are in the tables below. The calculation moves. Its write edge stays put.

## Measured counts and mapped estimates

| Trial | Cells | Flops | µm² | R2R (ps) | Interface (ps) | All (ps) | R2R (MHz) | Cycles | GM IPC | Suite (ms) |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| Base | 249615 | 22641 | 22185.657 | 1140.3964 | 1065.3617 | 1140.3964 | 876.888 | 420067081 | 0.584421 | 479.043 |
| D1 | 246858 | 23975 | 22260.190 | 1066.6759 | 1042.8525 | 1066.6759 | 937.492 | 505308045 | 0.492367 | 539.000 |
| D2 | 218852 | 23104 | 20287.516 | 978.9501 | 761.4661 | 978.9501 | 1021.503 | 593464297 | 0.401752 | 580.972 |
| D3 | 210728 | 22787 | 19797.424 | 872.0592 | 699.1340 | 872.0592 | 1146.711 | 495772247 | 0.464287 | 432.343 |
| D4 | 209606 | 22909 | 19796.257 | 1000.4076 | 656.6467 | 1000.4076 | 999.593 | 495877773 | 0.464144 | 496.080 |
| D5 | 209680 | 22909 | 19795.674 | 717.7661 | 656.6467 | 717.7661 | 1393.211 | 495877773 | 0.464144 | 355.924 |
| D6 | 209805 | 22910 | 19771.807 | 679.2951 | 656.6404 | 679.2951 | 1472.114 | 495877773 | 0.464144 | 336.847 |
| D7 | 209873 | 22917 | 19778.339 | 656.5394 | 656.6404 | 656.6404 | 1523.138 | 495877773 | 0.464144 | 325.563 |

Interface takes the maximum of input to register, register to output
and input to output. All includes both internal and interface paths.
GM IPC is the geometric mean of 22 per-image retirement rates. Every
row retires 236,802,283 instructions with the same results and digests.
Multiply each run's RTL cycles by its own register period in ps, sum
and divide by 10⁹ for milliseconds. This is one run of every image,
including Dhrystone 2.1, CoreMark 1.0, FIR plus dot and the 19 rebuilt
Embench-IoT 1.0 images. All use the same RV32I software multiplication
and direct scratchpad. No different optimization builds enter this set.


| Trial | ROB full (%) | PRF block (%) | Bank contention (%) | RAW cycles | Empty cycles/redirect |
| --- | ---: | ---: | ---: | ---: | ---: |
| Base | 39.00 | 6.36 | 15.81 | 71139153 | 10.00 |
| D1 | 48.00 | 6.92 | 13.80 | 76694606 | 12.00 |
| D2 | 35.46 | 6.54 | 10.53 | 160509487 | 13.00 |
| D3 | 24.54 | 5.77 | 14.40 | 135364123 | 13.00 |
| D4 | 23.91 | 6.12 | 14.31 | 131702590 | 13.00 |
| D5 | 23.91 | 6.12 | 14.31 | 131702590 | 13.00 |
| D6 | 23.91 | 6.12 | 14.31 | 131702590 | 13.00 |
| D7 | 23.91 | 6.12 | 14.31 | 131702590 | 13.00 |

ROB and PRF counts use the hardware backpressure events. Contention
means at least one bank has multiple ready operations. These events can
overlap. RAW is the simulator's priority-coded no-grant reason. Each
run has 15,053,569 redirects. Count empty cycles from the retiring miss
to the next retirement, excluding both endpoints. The drain simulator
charges the cleanup edge to that interval. See
[issue_sim.cpp](../../tests/sim/issue_sim.cpp) and the event assignments
at the end of the Chisel module.

## Locate the recurrence

Worst register setup period in ps for each destination, rounded here to one decimal. A dash means that family is absent. Group maxima are independent and cannot be added. The detailed files retain four decimals.

| Capture | Base | D1 | D2 | D3 | D4 | D5 | D6 | D7 |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| Fetch/PC | 1046.2 | 1015.9 | 979.0 | 872.1 | 1000.4 | 716.2 | 558.6 | 558.5 |
| Direction counters | 1051.5 | 977.0 | 712.1 | 712.1 | 642.6 | 679.3 | 679.3 | 600.7 |
| Decode | 828.6 | 585.5 | 796.8 | 665.9 | 658.9 | 717.8 | 498.5 | 498.5 |
| Rename reservation | 1067.1 | 602.0 | 644.4 | 642.1 | 658.7 | 715.6 | 521.1 | 521.1 |
| Dispatch | 982.8 | 804.3 | 643.1 | 664.6 | 636.4 | 696.1 | 614.6 | 614.6 |
| Rename map / free list | 1112.1 | 929.2 | 698.0 | 639.1 | 655.9 | 711.2 | 597.8 | 597.9 |
| Issue queue payload | 1140.4 | 675.3 | 686.4 | 682.5 | 519.2 | 517.3 | 475.5 | 470.6 |
| Pending bits and priority | 1040.1 | 952.4 | 711.4 | 580.7 | 554.0 | 554.0 | 553.8 | 553.9 |
| Ready scan | — | — | 410.6 | 410.6 | 410.6 | 410.6 | 410.5 | 410.5 |
| Select / grant | 1094.3 | 985.1 | 830.2 | 656.5 | 656.5 | 656.5 | 656.5 | 656.5 |
| Operand read | 929.4 | 597.0 | 556.6 | 553.0 | 553.0 | 553.0 | 553.0 | 553.0 |
| EX1 payload | — | 599.0 | 563.6 | 604.6 | 599.8 | 560.6 | 560.6 | 561.8 |
| EX2 or EX → WB | 991.6 | 597.1 | 468.9 | 468.9 | 543.8 | 543.8 | 468.9 | 468.9 |
| ROB and valid bits | 1114.2 | 1066.7 | 650.4 | 634.4 | 670.5 | 684.9 | 632.8 | 632.9 |
| Physical write inputs | 1071.0 | 1037.8 | 683.8 | 685.1 | 581.9 | 581.4 | 581.4 | 581.4 |
| Physical file | 251.9 | 251.9 | 252.1 | 605.7 | 616.3 | 616.1 | 526.7 | 526.7 |
| Busy bits | 1133.5 | 1044.4 | 631.5 | 570.4 | 605.6 | 638.6 | 535.9 | 535.9 |
| Head / count | 1028.5 | 862.5 | 448.3 | 434.9 | 405.9 | 403.5 | 408.6 | 450.3 |
| Head read and eligibility | 689.6 | 634.1 | 472.9 | 449.9 | 469.4 | 461.4 | 461.4 | 450.2 |
| Committed names | 1002.3 | 950.1 | 633.7 | 588.4 | 491.9 | 556.3 | 556.3 | 556.3 |
| Cleanup and trap | 949.9 | 929.1 | 690.2 | 599.3 | 548.9 | 530.5 | 530.5 | 517.0 |
| Store hold | — | — | 568.0 | 474.9 | 481.3 | 474.7 | 474.7 | 478.4 |
| Advance | — | — | — | — | — | — | 549.2 | 548.8 |

Each row below describes a single limiting path. FO is the maximum
reported fanout on the path after mapping. Buffer delay, including
HB cells, is part of logic delay. Excess is relative to 666.667 ps.
OpenSTA prints individual arcs and slack separately, so rounding
can affect the last digit of a sum.


| Trial | Launch | Capture | CQ (ps) | Logic (ps) | Setup (ps) | Excess (ps) | Levels | FO | Buffers/ps | Slowest logic cell/ps/FO |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| Base | `head[0]` | `queues_3_ext.Memory[5][0]` | 49.9044 | 1071.7836 | 18.7085 | 473.7294 | 30 | 10 | 5 / 331.1537 | HB2xp67 / 70.0240 / 10 |
| D1 | `head[0]` | `completion_2_ext.Memory[0][26]` | 56.9807 | 990.9641 | 18.7308 | 400.0089 | 31 | 10 | 2 / 128.6960 | HB2xp67 / 70.8500 / 10 |
| D2 | `fPc_0[5]` | `pc[5]` | 44.3579 | 914.4953 | 20.0971 | 312.2831 | 29 | 10 | 3 / 203.8894 | HB3xp67 / 70.7122 / 9 |
| D3 | `fPc_3[1]` | `pc[31]` | 45.1719 | 820.1347 | 6.7527 | 205.3922 | 24 | 10 | 1 / 93.2847 | HB4xp67 / 93.2847 / 10 |
| D4 | `pc[2]` | `fTaken_2` | 52.5147 | 939.8168 | 8.0760 | 333.7406 | 23 | 10 | 1 / 79.9157 | HB3xp67 / 79.9157 / 10 |
| D5 | `count[0]` | `d_0_op_dec_control_jump` | 61.2179 | 636.1867 | 20.3617 | 51.0991 | 11 | 10 | 4 / 336.7638 | HB4xp67 / 123.0336 / 10 |
| D6 | `bank_3_result_cause[3]` | `counters_16[1]` | 49.6096 | 609.5883 | 20.0971 | 12.6281 | 13 | 10 | 3 / 285.9691 | HB4xp67 / 114.0331 / 10 |
| D7 | `pending_1[2]` | `read_1_u_decoded_op_pc[0]` | 45.1719 | 590.4751 | 20.8924 | -10.1276 | 10 | 10 | 3 / 227.5086 | HB4xp67 / 88.9799 / 10 |

## What to keep

The experiment leaves every older generator available. D1 and D2
miss both the timing and time goals. D3 is the first to beat Base
on suite time. D4 loses even to Base. The target arithmetic worked,
but its new counter selection did not. D5 and D6 improve time and
still exceed the period budget. Keep their functional changes and
use D7 as the four-wide configuration. All four D4–D7 run files are
byte-identical, including all counters and retirement digests, as
are their cycle traces for the 40 cases at each wait setting and the
eight directed runs. The D7 head read takes 375.8439 ps to mark a
trainable branch. Four such bits and three mapped read address bits
account for seven more flops. The predictor limit drops to 600.6816 ps.

D7 has 10.1276 ps of margin to the register budget. Its 656.6404 ps
all-path estimate is limited by `pending_2[3]` to `events_pending[4]`,
an observation output. This leaves 10.0266 ps of margin at that
boundary, corresponding to 1522.904 MHz. The issue network limits
the internal estimate to 1523.138 MHz.
The matched setup reports have no maximum slew or capacitance
violations in these rows. The minimum register slack in the D7 hold
report is +46.5566 ps. None of these measurements establish placed
or routed closure. In particular, three buffers consume 227.5086 ps
on the selection path even without wires. The next physical experiment
would group the ready bits, selection gates and payload rows by bank
and repeat STA with wire and clock estimates. A second grant register
would need a reservation protocol to avoid duplicate issues.

D7 reduces mapped area by 10.85% from Base despite adding 276 flops.
The scoreboard, completion storage and physical writes have shorter
feedback loops. It loses 20.58% in geometric mean IPC. The one-row
snapshot inserts a bubble after each pop. A prediction discards the
sequential packet. The ordered prefix, conservative load wakeup and
three additional empty cycles per redirect all cost opportunities.
The latter alone account for 45,160,707 more empty cycles. The
18.05% higher cycle count still costs 32.04% less estimated time.
The one-wide S3 is quicker here at 254.945 ms. D7 needs 325.563 ms.
These comparisons hold the software inputs fixed.

### A delayed access, cycle by cycle

See `rtl/DeepNyte/rv32i/target/drain/speculation.6.exec` and
`speculation.6.trace` after the gate. PC offsets from `80000000` and
data are hexadecimal. Cycles are decimal.

| Cycle | Issue or retirement observation |
|---|---|
| 15 | Bank 0 issues the store at 10. Bank 1 issues the load at 14. |
| 21–26 | The external store waits. Younger work can issue. No younger access escapes. |
| 27 | Acknowledgment. Only the store retires. |
| 28 | The snapshot still excludes the load. |
| 29 | The load retires with forwarded data `x28 = 80002000`. No second external transfer. |
| 31 | The branch at 18 can issue. |
| 37 | The branch and the NOP at 1c retire together. |

The four-way gate and the shared SpecuNyte and QuadReorderNyte suites
exercise the other generator choices. Use `sbt test` from each of the
three `rtl/<project>/rv32i` directories. In addition to the gates,
we compared both the default and `retimed` DeepNyte elaborations
against the immediate parent `c36d2608a6cdc7d20af6009355d47234ccfa4959`.
Shared-source refactoring changes internal names. To repeat the
comparison, generate the two modes in each checkout and run the
following with Yosys 0.52, once per mode. Set `before` and `after` to
absolute generator directories without spaces.

~~~bash
yosys -p "
  read_verilog -sv $before/*.sv
  hierarchy -check -top RiscvSpeculative
  proc; flatten; opt_clean; memory_map; opt_clean; check -assert; rename -hide w:_*
  rename RiscvSpeculative ref
  design -stash ref
  read_verilog -sv $after/*.sv
  hierarchy -check -top RiscvSpeculative
  proc; flatten; opt_clean; memory_map; opt_clean; check -assert; rename -hide w:_*
  rename RiscvSpeculative testdir
  design -stash testdir
  design -copy-from ref ref
  design -copy-from testdir testdir
  equiv_make ref testdir miter
  hierarchy -top miter
  opt_clean
  opt_merge
  equiv_simple -short -seq 1
  equiv_status -assert
"
~~~

Hiding temporary wire **names** avoids matching unrelated numbered
expressions. It changes no function or timing exception. The check
discharged 25,325 default and 26,284 retimed equivalence cells. This
checks the two unchanged modes only. It makes no equivalence claim
between D7 and those modes. The earlier #60 source predates changes
to flush qualification and queue names. Direct internal matching
against that historical source left unresolved cells. Use the exact
revision associated with each historical mapping.


## Reproduce the experiments

Start with a new checkout of the linked commit for **each** row. Use
the public [tool and library setup](README.md), the pinned width study
in [issue_study](../../tests/sim/issue_study) and its original
`BOOK`. Copy the same verified `tests/sim/build/study` inputs to each
checkout, including `measurements.json`, `manifest.json` and the images.
Do not reuse a generator directory between revisions. `TOOLS` is the
absolute path of this review's `physical_design/asap7` directory.
`LEF` points at `asap7sc7p5t_28_R_1x_220121a.lef`. `ALL` is a new absolute
scratch path without spaces and `STUDY` is the common comparison directory
with the reference inputs and previous JSONs. Preserve all directories.

Choose `id` from `cycle1 cycle2 cycle drain1 drain2 drain3 drain4 drain5
drain6 drain` in order S1 through S3 and D1 through D7. The unsuffixed
IDs are the final versions. Use the linked test revision `02078bd` for
S3. Refer to [the controls](RETIMING.md) for Staged 1 and Retimed.

~~~bash
set -euo pipefail
export ASAP7_OUT="$ALL/mapped"
test ! -e "$ASAP7_OUT/$id"
case "$id" in
  cycle*)
    core=rtl/DuoIssueNyte/rv32i
    name=cycle
    top=RiscvCycle
    (cd "$core" && sbt 'runMain scabook.riscv.GenerateCycle')
    run=(python3 tests/sim/issue_study/cycle.py)
    ;;
  drain*)
    core=rtl/DeepNyte/rv32i
    name=drain
    top=RiscvSpeculative
    (cd "$core" && sbt 'runMain scabook.riscv.GenerateDeep drain')
    run=(python3 tests/sim/issue_study/window.py drain)
    ;;
esac
rtl="$core/generated/$name"
case "$id" in
  cycle1|cycle2|drain1|drain2)
    (cd "$core" && sbt "testOnly scabook.riscv.${name^}Spec")
    verilator --lint-only -I"$rtl" --top-module "$top" "$rtl/$top.sv"
    ISSUE_WIDTH="$name" tests/sim/build_issue_sim.sh
    ;;
  cycle) tests/sim/check_issue.sh cycle ;;
  drain*) tests/sim/check_window.sh drain ;;
esac
JOBS=6 "${run[@]}"
cp "tests/sim/build/study/$name.json" "$STUDY/$id.json"
mkdir -p "$ALL/rtl"
test ! -e "$ALL/rtl/$id"
cp -a "$rtl" "$ALL/rtl/$id"
"$TOOLS/map.sh" "$id" "$top" "$ALL/rtl/$id"
"$TOOLS/sta.sh" "$ASAP7_OUT/$id"
python3 "$TOOLS/budget.py" "$ASAP7_OUT/$id" "$ALL/stages/$id"
python3 "$TOOLS/experiment.py" "$ASAP7_OUT/$id" "$STUDY" --lef "$LEF"
~~~

Run the following Bash loop on the early S1, S2, D1 and D2 binaries.
Use `suite` from the matching completed gate, `tests/output/conformance/cycle`
at S3 for scalar or `tests/output/conformance/drain` at D3 for DeepNyte.
`TRACE` is the path to `tests/riscof/issue_trace.py` in this review.
The saved simulator hash must match the file used for the workload run.

~~~bash
sim=tests/sim/build/drain_sim
if [[ "$name" == cycle ]]; then sim=tests/sim/build/issuecycle_sim; fi
mkdir -p "$ALL/replay/$id"
for wait in 0 6; do
  n=0
  while read -r elf; do
    n=$((n+1))
    ref="$(dirname "$elf")/../ref"
    t="$ALL/replay/$id/$n-$wait"
    "$sim" --elf "$elf" --wait-cycles "$wait" --signature "$t.sig" \
      --trace "$t.trace" --log "$t.log"
    cmp "$ref/Reference-Spike.signature" "$t.sig"
    python3 "$TRACE" "$t.trace" "$ref/spike.log" "$elf"
  done < <(find "$suite" -path '*/dut/test.elf' | LC_ALL=C sort)
  test "$n" = 40
done
~~~

The gates use 40 architectural cases (40 ELF hashes and 39 distinct loaded images) and both
memory settings. Both fence cases have identical loaded bytes. We checked
Spike signatures and 84,054 retirements per trial at each latency.
D3 through D7 additionally ran `pairs`, `width_stress`, `rob_wrap`
and `speculation` at both settings. See [SpeculationSpec.scala](../../rtl/SpecuNyte/rv32i/src/test/scala/scabook/riscv/SpeculationSpec.scala)
and the [extra stress cases](https://github.com/Ypologist/KryptoNyte/commit/e828bb2a03097e519065899fcbaa3eb6f0620ed0)
for delayed stores, precise faults, redirects and repeated WAWs across
three ROB wraps. For the selected scalar tests see [CYCLE.md](CYCLE.md).
These suites provide bounded evidence. They cannot prove all legal RV32I
programs or all response schedules.

To reproduce the combined report, keep the earlier flow variables
through `RETIMED` and `STAGED`. Include the preceding 21 mapped rows
in `ASAP7_OUT`. The checker verifies the SHA-256 of each generated
file set against [inputs.sha256](inputs.sha256). The stage checker
also compares its unrestricted report byte for byte and accounts for
every mapped flop.

~~~bash
export CYCLE="$ALL/rtl/cycle" DRAIN="$ALL/rtl/drain" TRIALS="$ALL/rtl"
"$TOOLS/study.sh" check
python3 "$TOOLS/report.py" "$ASAP7_OUT" "$ASAP7_LIB" --lef "$LEF" \
  --study "$STUDY" --balanced --retimed --staged --cycle --drain --trials
for key in drain5 drain6 drain; do cmp "$STUDY/drain4.json" "$STUDY/$key.json"; done
~~~

### Run fingerprints

SHA-256 of the complete 22-image JSON files, before any rounding.

~~~text
3c65dbd41a318623fc193612473c8268349ee6bed63587f05c65b639132ef8d7 cycle1
8954a721a00f2c2404b8c4d35db199a529d27dbecaeeeaa0b1e5471bc0e55657 cycle2
22729c0865e5d5f36596e6ef2352e4acb67f9dc903c32fa540887751ac3972b3 cycle
fc680f3f3e1818f3b916bd06e195615028330694006d6c492fcd61ab6bca5f22 drain1
7e99dfb8d0391c93e10bcb0570061e42a26f3c0487bbd5c9c06e7d2416a1a325 drain2
dc1ad0633468e1f538bce4eaddf143fc50b32809b27c9208445d208c51acb55c drain3
9aa6d48f49c75931e7ecc90fd6494dc281df460951705fa7568b0c789f40f8c1 drain4
9aa6d48f49c75931e7ecc90fd6494dc281df460951705fa7568b0c789f40f8c1 drain5
9aa6d48f49c75931e7ecc90fd6494dc281df460951705fa7568b0c789f40f8c1 drain6
9aa6d48f49c75931e7ecc90fd6494dc281df460951705fa7568b0c789f40f8c1 drain
~~~
