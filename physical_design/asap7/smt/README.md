# SimulNyte study

The [hardware and reference gate](../../../rtl/SimulNyte/rv32i/README.md)
give the masks, reset protocol, precise trap behavior and per-hart
storage. This study uses the same four execution pipelines at every
hart count. Adding harts increases the number of reserved windows.
Consequently this experiment cannot isolate the value of scheduling
alone at fixed storage or area.

## Rebuild from source

Use a clean build of the proposed public revisions. Follow the
[ASAP7 tool and library recipe](../README.md#recreate-the-inputs)
and the [image and simulation recipe](../../../rtl/SimulNyte/rv32i/README.md#run-the-throughput-experiment).
Use Bash from the KryptoNyte root, with absolute paths to a fresh
scratch directory and to the TT library. The mapper needs path names
without spaces. Set `LC_ALL=C` for a reproducible expansion of `*.sv`.
Leave the generated RTL, Verilator build, study inputs and results
together until all checks finish.

~~~bash
export PD="$PWD/physical_design/asap7"
export ASAP7_OUT="$scratch/mapped"
export LEF="$ORFS/lef/asap7sc7p5t_28_R_1x_220121a.lef"
# After tests/sim/check_simul.sh and the Chapter 19 measurements
"$PD/map.sh" drain RiscvSpeculative "$PWD/rtl/DeepNyte/rv32i/generated/drain"
"$PD/sta.sh" "$ASAP7_OUT/drain"
for n in 1 2 4; do
  rtl="$PWD/rtl/SimulNyte/rv32i/generated/simul$n"
  "$PD/map.sh" "simul$n" RiscvSimul "$rtl"
  "$PD/sta.sh" "$ASAP7_OUT/simul$n"
  python3 "$PD/budget.py" "$ASAP7_OUT/simul$n" "$scratch/budgets/simul$n"
done
"$PD/smt/pilot.sh" "$scratch/energy"
python3 "$PD/smt/test_summary.py" -v
python3 "$PD/smt/summary.py" --results "$scratch/results" \
  --mapped "$ASAP7_OUT" --d7 "$ASAP7_OUT/drain" --budgets "$scratch/budgets" \
  --liberty "$ASAP7_LIB" --lef "$LEF" --power "$scratch/energy" --out "$scratch/tables"
~~~

The supplemental energy measurement can be omitted by skipping
`pilot.sh` and dropping `--power`. The rest of the study uses only the
original performance SDC. For archived D7 evidence supply the unchanged
mapped `drain` directory. The analyzer checks all four source-set hashes,
netlist identity, the measured TT area against cell counts and LEF,
and the limiting launch/capture pair against the union of the timing
groups. It rejects incomplete job counts and changed binaries or raw
statistics. The pilot requires the Linux GNU make object layout of
Verilator 5.032 with the same compiler and include path. The tested
compiler was g++ 15.2.0. It also needs disk for the temporary Yosys
JSON and memory for the largest flat design.

## Interpret the six tables

* **smt-timing.csv** reports cell count, flop count, cell area in square
  micrometres and setup periods in ps. The **r2r** clock uses 1,000 ps
  minus the worst register-to-register slack. **overall** retains the
  limiting path including the external ports. Divide 1,000,000 by a
  period in ps for MHz. Separate **memory**, **inputs**, **outputs**
  and **through** columns show the interface limits. For **hold** the
  value is a slack, in ps. These are mapped estimates at ASAP7 RVT TT,
  0.70 V, 25 °C with 2 fF loads, 50 ps input slew, zero I/O delays,
  ideal clocks and standard-cell storage. There are no routed wires or
  modeled scratchpad access delays.
* **smt-stages.csv** partitions all registers by capture family and
  reports the worst path into each. Strip just the shared lane or
  private context prefix for classification. Keep the exact launch and
  capture names in the report. Clock-to-Q plus combinational delay plus
  setup gives the period. Buffer delay is already in combinational delay.
  A path between two contexts can be a shared grant changing which hart
  may consume a result. There is no inter-hart register bypass.
* **smt-harts.csv** has one row per measured job. Cycles count from its
  batch launch through its final acknowledged store. IPC and MIPS use
  this active interval. Added cycles and added milliseconds measure
  lateness relative to the same job alone on SimulNyte 1. Cycle slowdown
  is active cycles divided by solo cycles. Time slowdown also includes
  the corresponding R2R periods. The projected start and finish columns
  serialize batches of a cohort with zero launch cost and no refill of
  empty slots. Every batch begins with fresh state. The host can evaluate
  these independent batches in parallel. Projected times describe one
  modeled machine. They exclude host scheduling, reset and setup.
* **smt-batches.csv** reports the longest job duration as makespan.
  Divide all retired instructions by this cycle count for aggregate IPC.
  Each hart's progress is its solo cycles divided by its concurrent
  cycles. For a batch of n, Jain's index is the square of the sum of
  progress values divided by n times the sum of their squares. One
  indicates equal relative progress even if every job runs slowly.
  Report worst slowdown alongside it. Mixed cycles have winners from
  multiple harts. Contested cycles have an unsuccessful ready nominee.
  They can overlap. Issue utilization counts speculative grants divided
  by four times the makespan. A granted instruction can later be squashed.
* **smt-work.csv** compares the same useful work. Each copies row models
  four identical jobs. Each suite row covers 88 jobs, four copies of
  every image. The copies and suite rows repeat each measured batch
  4/n times. Each mix already has all four jobs in 4, 2 or 1 measured
  batches and has multiplier one. Sum batch makespans, never individual
  overlapped times. Aggregate IPC is total retired divided by total
  cycles. The geometric mean of batch IPC is a separate diagnostic.
  R2R milliseconds are cycles × period in ps divided by 10⁹. Speedup
  uses the corresponding one-hart time divided by this time. The all-path
  estimate uses each design's own overall period for both times. Throughput
  is total instructions or jobs per estimated second. MIPS per mm² uses
  only mapped cell area.
* **smt-energy.csv** is an optional settled-activity estimate for two
  specific homogeneous workloads. Reproduce it before using any values.

## What the power calculation includes

The port capture reuses the existing Verilated DUT. Sample after settling
and before each active edge, including two reset frames for initialization.
A second simulator reads a Yosys graph of the very same flat mapped
netlist. It rejects unknown gates, multi-driver nets, feedback loops in
combinational logic and any output mismatch on any measured edge.
The negative-output DFF follows the Liberty next-state rule QN = !D
at a rising edge. The replay omits reset from activity and compares
all outputs including idle data. The table checker requires identical
instrumented and normal batch statistics including the retirement digest.

Annotate every mapped cell output and non-clock primary input with its
observed toggles per cycle and high fraction. Count transitions only
between consecutive measured samples. There is no transition into the
first sample. The clock is defined by the SDC. The annotation count
covers drivers. It excludes cell input pins, top-level output pins and
the clock port. OpenSTA uses characterized internal, switching and
leakage terms. The pilot uses a **separate common 2 ns period (500 MHz)**
below all estimated interface limits at the same voltage, loads and slew.
Divide reported watts × 2 ns × batch cycles by the number of completed
copies for nJ per job. This apportions total batch energy across equal
jobs. It cannot resolve an individual hart's power.

This limited estimate omits intra-cycle glitches, extracted wiring,
a clock distribution network, memories external to the core, off-chip
I/O circuitry and system power. The flops and their local internal
power remain in the mapped design. No extrapolation to the whole suite,
energy-efficiency ranking on other workloads, or claim about silicon
follows from these two examples.

See the [measured batches, stage budgets and pilot results](RESULTS.md).
