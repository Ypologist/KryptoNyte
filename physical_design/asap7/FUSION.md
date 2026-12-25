# D7 control-transfer fusion

Can one issue grant stand in for two architectural instructions? This
experiment holds the single-thread DeepNyte D7 width (four), ROB (32),
physical registers (64), predictor, 12 stages through completion read,
commit and scratchpad constant. It reserves both destination tags and
both retirement slots. It changes no binary or ISA. None of the
simultaneous-multithreading designs participates.

## Determine the opportunity before changing the scheduler

[RV32I v2.1, control transfers](https://docs.riscv.org/reference/isa/v20260120/unpriv/rv32.html)
identifies two same-link-register call idioms. Test LUI or AUIPC
followed at PC+4 by a legal JALR, with all three register fields x1
or all three x5. Discard a dynamically nonadjacent predecessor.
Ordinary conditional branches already compare their operands. Separately
look for a legal branch over two words (+12) followed by AUIPC and
JALR through its nonzero destination, even if JALR writes x0.

The linked suite contains **zero** examples of either pair and zero
such triples. The static scan checks every aligned word of each image.
This overapproximates code, so a zero is conclusive. Positive hits
would require code inspection. An independent check of the executable
sections in the 21 matching linked ELFs agrees. The DSP input is a flat
356-byte file. No text boundary is assumed there.

The D7 census inspected 236,802,283 retirements, including 2,846,521
JALs writing x1 or x5 and 2,867,763 JALRs. It found **zero dynamic
eligible pairs** and **zero dynamic triples**. Each complete sequence
of seven-word retirement records matched its prior SHA-256 digest.
Many JALRs implement returns. There is no observed case for fusing a
conditional triple. Its condition would also have to guard both
following effects and preserve all three possible entry PCs.

A JAL in a final binary does not reveal whether the compiler emitted it
directly or the linker shortened a call. The suite keeps the existing
RV32I software-multiply inputs, including the original O1 images.
[The small control](../../rtl/DeepNyte/rv32i/src/test/resources/calls.S)
isolates relaxation by linking a single RV32I object twice. With
`--no-relax` there are two AUIPC and two LUI call sites. With
`--relax`, LLD 21.1.8 replaces both AUIPC pairs with JAL. The LUI
sites remain. Link choice and hardware choice are separate variables.

## What changed in the hardware

The [D7 control](https://github.com/Ypologist/KryptoNyte/tree/cf96c53c486a8f6eac3fd42c0d21c43dc986346a)
predicts sequential execution for JALR. See [RiscvSpeculative.scala](../../rtl/SpecuNyte/rv32i/src/main/scala/scabook/riscv/RiscvSpeculative.scala)
and [GenerateDeep.scala](../../rtl/DeepNyte/rv32i/src/main/scala/scabook/riscv/GenerateDeep.scala).

~~~text
D7  decode U,J -> rename both -> grant U -> wake J -> grant J -> ordered U,J
F1  decode U,J -> reserve upper -> rename target -> queue U  -> ordered U,J
F2  decode U,J -> reserve hi,lo -> correct page  -> queue U  -> ordered U,J
~~~

* [F1](https://github.com/Ypologist/KryptoNyte/commit/9497fea949de216f2367c8c01881c8499ab81a5b)
  uses `Window.fusion`. `CallPair.encoding` and `linkPlans` examine two
  live slots of one decoded packet. No previous packet is remembered.
  A redirect, invalid slot, unrelated register, illegal function, fetch
  fault or target with bit 1 set leaves the ordinary paths in charge.
  JALR clears bit 0. RV32I's aligned PC and either upper operation give
  a base divisible by four. Bit 1 is therefore known from the immediate.
* Dispatch prepares J's target, link and original instruction in the
  adjacent completion slot. Its pending bit stays clear. The preceding
  U must complete through its normal lane before the prefix can retire
  either member. J ends that prefix. Its name remains busy until commit.
  The upper write occurs through the normal ALU path. The link takes
  D7's registered load write port. No memory operation can retire with
  it. Registered recovery clears younger work, including any prepared
  but uncommitted link. There is no extra ALU, prediction or bypass to
  another thread.
* [F2](https://github.com/Ypologist/KryptoNyte/commit/bab6d4210f7e024e4c3ac6883a0a01338f4b6bfd)
  sets `splitTarget`. Reserve the upper 20-bit sum in parallel with
  the low 12 bits of the PC (zero for LUI) plus the signed JALR offset.
  This second result spans −2048 through 6142. Bits 13 and 12 give the
  signed page correction −1, 0 or +1. Apply it to the high part at
  rename. Both candidates use the same stalls, clear bit 0, and check
  the result against the original upper value plus the signed offset.
  The earlier F1 and D7 generated synthesis inputs still match byte for byte.

### Which instruction faults?

[The precise test](../../rtl/DeepNyte/rv32i/src/test/scala/scabook/riscv/FusionPrecisionSpec.scala)
uses cycle 1 for the first active clock. An older store of seven waits
six clocks and retires on cycle 23. AUIPC at 0x80000008 produces
0x80000008. With offset 13 the fused pair retires on cycle 25 in two
slots. The JALR writes 0x80000010. At cycle 39 its target's first
consumer writes 0x80000011. A fetch error at the target preserves both
earlier writes. With offset 15 the aligned-pair check rejects fusion.
AUIPC still retires on cycle 25. At halt on cycle 26 the PC is
0x8000000c, cause 0 and trap value 0x80000016. No link or younger
store retires. An error on the older store suppresses the entire pair.

The tests also cover x5, a JALR fetch fault, a skipped upper word,
changed packet boundaries after redirects, a second speculative pair,
both page-carry directions and reset with a store stalled. The educational
trap interface has no asynchronous interrupt source, privileged handler,
CSR update or resume operation. It tests precise synchronous exceptions.
No claim is made about interrupting between fused members.

### What the counters mean

The front end still fetches and decodes both words. `fetchEdges`
counts clocks with D7's front end enabled and no redirect over a
successful run through the terminal store. It includes speculative
packets and excludes no slots based on final usefulness. Do not use it
for fault-stop runs. `issued` counts all bank grants, including work
subsequently squashed. Utilization is grants divided by four times
cycles. `retired` counts original instructions. `macros` subtracts one
for each committed fused call. IPC here uses original retirements.

On this design only one row can retire per cycle. The hardware checks
the equivalence between a folded member and the adjacent accepted
encoding within the group. The simulator counts these groups on the
fusion builds. [The separate grant audit](../../tests/sim/issue_study/check_calls.py)
matches every retirement against issue PCs since the last redirect on
the directed programs. It verifies one surviving grant for a folded
pair and checks both writes against Spike. A wrong-path occurrence of
a PC before a redirect cannot justify its later grant. Five of six
eligible pairs in `link_pairs.S` fuse. The producer at +0xac ends its
packet. Its JALR at +0xb0 issues independently. The pair at +0x3c
stays together across a natural 16-byte boundary because this fetch
packet starts at +0x34.

[The port-sharing regression](https://github.com/Ypologist/KryptoNyte/commit/135ffda3d12060430cae7f12e077cece6c5cf15d)
puts store, load, upper instruction and JALR in a single row. A
forwarded load retires at cycle 20 and the pair at 22. An external load
retires at 25 and the pair at 27. The consumer adds the two distinct
values. The test checks the memory transfers, both register writes
and the prohibition on retiring a load and link on the same edge.

## What changed in the results

All three designs passed sbt tests, Verilator lint, 40 RV32I architectural
ELFs against Spike at normal latency and the same 40 with variable waits.
All 66 full workload runs matched image, result and retirement digest.
These tests cover the selected RV32I environment. Each design spends
495,877,773 clocks retiring 236,802,283 ISA instructions and as many
macros. All see 346,423,979 fetch edges and 423,109,793 issue grants
(21.33% of slots). Aggregate IPC is 0.47754 and the geometric mean of
the 22 IPCs is 0.4641. Zero pairs fused. The conversion fraction for
eligible pairs is undefined when there are none.

These are Yosys/ABC and OpenSTA mapped pre-layout estimates at ASAP7
RVT TT, 0.70 V, 25 °C. The clock constraint is 1,000 ps, ideal clock,
zero I/O delay, 50 ps input transition and 2 fF output load. Times are
sums of measured cycles multiplied by that design's register-to-register
(R2R) period. Area is the sum of LEF cell areas, including flop storage.

| Model | Cells | Flops | Area (µm²) | R2R (ps) | All paths (ps) | R2R MHz | Suite ms |
|---|---:|---:|---:|---:|---:|---:|---:|
| D7 drain | 209873 | 22917 | 19778.34 | 656.5394 | 656.6404 | 1523.1 | 325.563 |
| F1 fusion | 227179 | 23228 | 20950.19 | 737.3945 | 737.3945 | 1356.1 | 365.658 |
| F2 fusion2 | 227225 | 23231 | 20951.53 | 704.7479 | 704.7479 | 1418.9 | 349.469 |

| Worst capture in each group (ps) | D7 | F1 | F2 |
|---|---:|---:|---:|
| Issue to read | 656.5394 | 656.5394 | 656.5394 |
| Target preparation | absent | 737.3945 | 629.8664 |
| ROB and completion | 632.9320 | 705.2779 | 704.7479 |

F1 removes a dependent issue but adds a full signed add after the
upper sum. The longest path runs from `renameOps_3_op_dec_rs2[3]`
to `linkPlans_3_target[31]`. The launch name reflects an instruction
bit shared with the immediate. JALR reads only rs1. Clock-to-Q, logic
and setup cost 42.7842 + 675.8727 + 18.7375 ps. F2 shortens this
group by 107.5281 ps without adding a stage. The limiter moves to
`count[0]` through allocation control to
`completion_2_ext.Memory[3][1]` at 42.7842 + 643.2558 + 18.7078 ps,
including 352.6327 ps of buffering, maximum fanout 10. Preparing a
completion at dispatch adds a write choice to this array. Both
variants miss 666.667 ps. The next candidate would isolate the
prepared link in separate per-row storage and measure the resulting
read selection cost. No such timing improvement is assumed here.

### Dense call control, zero extra wait

The control executes a four-call loop 256 times. Each executable
is compared only to itself. F1 and F2 have identical cycle counts,
grants, fetch edges and committed records for each executable.

| Link option | Model | ISA | Fused | Macros | Cycles | ISA IPC | Fetch edges | Grants | R2R µs |
|---|---|---:|---:|---:|---:|---:|---:|---:|---:|
| no-relax | D7 | 4621 | 0 | 4621 | 33351 | 0.13856 | 28985 | 40222 | 21.8962 |
| no-relax | F1 | 4621 | 1024 | 3597 | 30271 | 0.15265 | 27442 | 25128 | 22.3217 |
| no-relax | F2 | 4621 | 1024 | 3597 | 30271 | 0.15265 | 27442 | 25128 | 21.3334 |
| relax | D7 | 4109 | 0 | 4109 | 26691 | 0.15395 | 23607 | 21289 | 17.5237 |
| relax | F1 | 4109 | 512 | 3597 | 24643 | 0.16674 | 22325 | 16944 | 18.1716 |
| relax | F2 | 4109 | 512 | 3597 | 24643 | 0.16674 | 22325 | 16944 | 17.3671 |

All eligible calls in each loop fused. The first unrelaxed call
retires at cycles 15 and 19 on D7 and in two slots at 15 with fusion.
The first callee instruction moves from 33 to 29. Redirect counts are
unchanged within each link option. Earlier recovery also eliminates
wrong-path grants. Cycle savings of 9.24% and 7.67% still leave F1
slower on both loops. F2 reduces their estimated times by 2.57% and
0.89%. On the unchanged suite it costs 5.93% more area and 7.34%
more estimated time. Retain D7 as the reference and both options as
experiments. None of these controls enters the 22-image aggregate.

## Repeat the comparison

Start in the repository root. Use the [Chapter 19 image recipe](../../rtl/DuoIssueNyte/rv32i/STUDY.md)
and its `BOOK` setting. Keep the original
`tests/sim/build/study/{manifest.json,measurements.json}`, images and
the original D7 reference. Use the [ASAP7 recipe](README.md#recreate-the-inputs)
to provide the exact TT library, OpenSTA and LEF. Use Bash and a new
absolute `scratch` path without spaces. The gate uses sbt 1.12.9,
Scala 2.13.18, Chisel 7.15.0, Verilator 5.032, Spike, the existing
RISCOF setup, Clang/LLD 21.1.8 and the GNU RISC-V bare-metal tools.

~~~bash
set -euo pipefail
export LC_ALL=C
pd="$PWD/physical_design/asap7"
cfg="$PWD/rtl/DeepNyte/rv32i"
study="$PWD/tests/sim/issue_study"
export ASAP7_OUT="$scratch/mapped"
mkdir -p "$scratch"
python3 -B "$study/test_calls.py" -v
for model in drain fusion fusion2; do
  bash tests/sim/check_window.sh "$model"
  D7_CALL_COUNTS=1 JOBS=4 python3 -B "$study/window.py" "$model"
  if [[ "$model" == drain ]]; then
    python3 -B "$study/call_census.py" "$scratch/census.csv"
  fi
  "$pd/map.sh" "$model" RiscvSpeculative "$cfg/generated/$model"
  "$pd/sta.sh" "$ASAP7_OUT/$model"
  python3 "$pd/budget.py" "$ASAP7_OUT/$model" "$scratch/budgets/$model"
done
bash tests/sim/check_calls.sh "$scratch/calls"
python3 -B "$study/call_report.py" --census "$scratch/census.csv" \
  --calls "$scratch/calls" --liberty "$ASAP7_LIB" --lef "$LEF" \
  --mapped "$ASAP7_OUT" --budgets "$scratch/budgets" --out "$scratch/tables"
~~~

One can instead pass `--saved DIRECTORY` to the census with D7's
unmodified seven-word little-endian streams named `<program>.raw`.
The digest and expected length are still checked. Use the ordinary D7
JSON without the optional call counters to replay historical D4-to-D7
counter equality in earlier book revisions. Keep the extended D7 JSON
with the fusion study. Never use a stale log or a different simulator
configuration with these tables.

The two additional generated choices use the original D7 top and
port list. The tests compare 40 architectural ELFs at both immediate
and variable latency, then directed programs, signatures and exact
retirements. The call gate compares three programs on three cores at
two wait settings, including all Spike results and surviving issue
grants. The table generator checks the raw simulation counters, image
and retirement identities, synthesis inputs, emitted clock, all 168
data inputs and 747 outputs, stage coverage and netlist hashes. Stage
maxima are separate paths. The estimates exclude routing and silicon
effects.
