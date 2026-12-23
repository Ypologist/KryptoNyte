# Partitioning a single-issue processor for a 666.667 ps budget

## Engineering change record

The four designs below use exactly the same ordered data port, scratchpad
contract, RV32I binaries and ASAP7 flow. The original [staged
core](RETIMING.md) stays available. All source paths in this record are
relative to [the Scala package](../../rtl/DuoIssueNyte/rv32i/src/main/scala/scabook/riscv).
Follow the commit links for exact patches, including the rejected versions.

~~~text
S0   IF | ID + tag match | EX bypass + ALU + redirect | MEM/WB
S1   IF | ID + MEM mux   | EX ALU                     | MEM/WB + redirect
S2   IF | ID + MEM mux   | EX1 slices | EX2 finish   | MEM/WB + redirect
S3   IF | ID + MEM/EX2   | EX1 slices | EX2 + redirect | MEM/WB
          ^                              |
          +---- youngest ready value ----+
~~~

* [S0](https://github.com/Ypologist/KryptoNyte/commit/e6542a7dfaba0f5498972655e71dca83a0503f52)
  uses `RiscvSuperscalar2Way.scala`, `InOrder(1, staged=true)`. One
  `forwardA` select feeds arithmetic, target selection and fetch. Predict
  sequentially. An adjacent ALU consumer issues immediately, a load consumer
  waits one cycle, and a taken transfer costs two empty retirement cycles.
* [S1](https://github.com/Ypologist/KryptoNyte/commit/c302dc54a5e42489e75b22b505d3e2fc1b1d1ed5)
  adds `RiscvCycle.scala`. Test whether removing EX operand selection and
  PC redirection alone suffices. In `RiscvCycle.read` choose RF or MEM
  before EX. The EX destination interlocks ID. Feed the PC from `m.target`
  and invalidate younger slots on `kill`. All adjacent dependencies now
  cost one bubble, taken transfers three. Reject. The PC path shrank by
  485 ps but the unsliced ALU was almost as long as the original path.
* [S2](https://github.com/Ypologist/KryptoNyte/commit/a0d629374bbb3733821a24b580bda990bdb2b717)
  tests whether separating carry formation and selection can fit the budget.
  In `SlicedExecute.scala`, `start` computes four independent pairs of
  nine-bit sums for carry-in 0/1, parallel half comparisons and a shift by
  bits 2:0. Capture `y` and `yv` with the instruction, store value and link.
  `finish` selects carries, combines compares and shifts by 0/8/16/24.
  The right shifter preserves an explicit sign or zero guard bit. The adder
  also forms addresses and targets. S2 meets the mapped target but delaying
  both feedback loops costs two adjacent dependency bubbles and four per
  taken branch. Keep as a timing control only.
* [S3](https://github.com/Ypologist/KryptoNyte/commit/b03a56a814d1d0845bf5102fe91cbd4104cd3b0f)
  spends some EX2 slack to recover useful work. `RiscvCycle.read` selects
  the younger EX2 result ahead of MEM, and `result.target` drives fetch.
  In the absence of memory waits this costs one adjacent ALU bubble,
  two for a load and three per taken transfer. `waitMem` freezes the
  pipeline. The redirecting operation advances to MEM unless an older
  fault wins. Only MEM can update registers, request a transfer or trap.
  Select S3 for the lowest total time. [Additional guard-bit
  tests](https://github.com/Ypologist/KryptoNyte/commit/02078bd04dd127c7e7a650a36075aaae24d1ca06)
  use the same hardware.

## Measurements and cost

See the [common flow](README.md). Max mapped RVT TT, 0.70 V, 25 °C,
2 fF outputs, 50 ps input slew, zero I/O delays, ideal 1000 ps test clock,
flop arrays and no interconnect parasitics. Evaluate the 666.667 ps goal
by subtraction. No masking, clock change, layout or signoff. Here R2R also
limits all paths. Interface is the worst of in→reg, reg→out and in→out.

| Trial | Cells / flops | µm² | R2R ps | Interface ps | R2R MHz | RTL cycles | GM IPC | Estimated ms |
|---|---:|---:|---:|---:|---:|---:|---:|---:|
| S0 | 16141 / 1542 | 1432.791 | 990.9430 | 912.399 | 1009.140 | 330419228 | .748171 | 327.427 |
| S1 | 15945 / 1540 | 1417.774 | 973.7569 | 568.567 | 1026.950 | 412221281 | .613748 | 401.403 |
| S2 | 16401 / 1854 | 1519.061 | 598.7325 | 508.265 | 1670.195 | 529309596 | .486455 | 316.915 |
| S3 | 16608 / 1854 | 1531.133 | 613.7755 | 498.032 | 1629.260 | 415372446 | .595722 | 254.945 |

IPC is the geometric mean of the 22 per-image ratios. Every trial retires
236,802,283 instructions. Sum each run's cycles × its design period in ps
and divide by 10⁹ for milliseconds. S2 spends 107,824,489 issue cycles on
non-load RAW interlocks. S3 spends 36,227,182 and another 6,631,971 on
load use. S3 adds 312 flops and 6.86% mapped area over S0. Even with
lower IPC, its suite takes 22.14% less estimated time.

Worst path to each capture group in ps, including clock-to-Q and setup.
The ID group includes packet enable and PC, EX1 includes both operand
latches, slices are the EX1→EX2 partial results and valid.

| Destination | S0 | S1 | S2 | S3 |
|---|---:|---:|---:|---:|
| Fetch PC | 990.943 | 506.269 | 543.653 | 584.064 |
| ID | 899.378 | 577.260 | 588.117 | 613.776 |
| EX1 inputs | 908.002 | 521.195 | 585.830 | 613.296 |
| Slices | — | — | 598.733 | 594.460 |
| MEM | 968.378 | 973.757 | 466.244 | 482.126 |
| RF | 566.185 | 639.918 | 556.986 | 556.385 |
| Trap | 463.516 | 446.027 | 446.128 | 443.823 |

The slowest combinational cell column gives the output arc and load fanout.
Buffer time is included in logic. All four worst paths peak at fanout 10.

| Trial | Launch → capture | Q + logic + setup ps | Levels | Buffers ps | Slowest cell ps / fanout |
|---|---|---:|---:|---:|---|
| S0 | forwardA → fetchPc[31] | 55.489 + 928.904 + 6.550 | 27 | 61.875 | NOR5xp2 87.714 / 5 |
| S1 | x_op_inst[3] → m_data[31] | 46.621 + 908.564 + 18.572 | 29 | 100.542 | HB3xp67 100.542 / 10 |
| S2 | x_op_dec_control_aluOp[0] → y_one_1[7] | 46.621 + 531.365 + 20.747 | 16 | 146.276 | HB4xp67 107.386 / 6 |
| S3 | d_inst[0] → d_inst[0] | 50.244 + 555.306 + 8.226 | 15 | 233.362 | HB3xp67 93.629 / 10 |

## Repeat one row

Use a fresh checkout at each linked revision with the [width study](../../tests/sim/issue_study)
manifest, reference results, matching `BOOK` and 22 images. Follow the
[tool setup](README.md). Keep `ASAP7_OUT` unique per row and set `TOOLS`
to this PR's `physical_design/asap7` for the reporting commands. The
study validates every image hash, result and architectural stream against
width one. No alternative compiler optimization or benchmark substitution.

~~~sh
core=rtl/DuoIssueNyte/rv32i
pd=physical_design/asap7
(cd "$core" && sbt 'runMain scabook.riscv.GenerateCycle' 'testOnly scabook.riscv.CycleSpec')
rtl="$core/generated/cycle"
verilator --lint-only -I"$rtl" --top-module RiscvCycle "$rtl/RiscvCycle.sv"
ISSUE_WIDTH=cycle tests/sim/build_issue_sim.sh
# For S3 also run the full acceptance gate before measuring.
tests/sim/check_issue.sh cycle
JOBS=6 python3 tests/sim/issue_study/cycle.py
"$pd/map.sh" cycle RiscvCycle "$rtl"
"$pd/sta.sh" "$ASAP7_OUT/cycle"
python3 "$TOOLS/budget.py" "$ASAP7_OUT/cycle" "$ASAP7_OUT/budget"
python3 "$TOOLS/experiment.py" "$ASAP7_OUT/cycle" tests/sim/build/study --lef "$LEF"
~~~

For S0 use [the existing commands](RETIMING.md) and the same two reporting
commands with `staged`. `budget.py` compares its unrestricted report byte
for byte and checks that every flop is classified. It emits per-group
reports and `budget.csv` with individual cell delays, fanout and excess.
S1 and S2 passed the directed Chisel test, lint and all 22 comparisons.
S3 also passed the full seven-test scalar suite, two directed ELFs and
40 architecture cases at both normal and variable response latency with
Spike signatures and retirement records. The 40 cases have 39 unique
binaries. These checks cover the available suite only.

Use a fresh generator output directory. Leaving an unused S1 `RiscvALU.sv`
in the wildcard input changed mapper ordering. Those diagnostic S2/S3
runs yielded 604.9338/613.7755 ps and 1519.251/1531.323 µm². The table
uses clean inputs. To reproduce that sensitivity, add only the S1 ALU file
to a separate copy of the S2 or S3 output before mapping. The clean
input hashes from `sha256sum *.sv | LC_ALL=C sort -k2 | sha256sum` are

~~~text
e702bb62c2143636ddb04b9d8ed6fd13d2adffd4ebc40d879f24d61d815f79d0  S1
bed70eabc6df063e3cda3cdf888359af25c25975a27921a55e9184a30f234d45  S2
0b603cd4848da5257dec503beafe0496881a81e410b2c963b646822d1b2522df  S3
~~~
