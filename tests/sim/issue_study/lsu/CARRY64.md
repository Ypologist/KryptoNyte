# The cumulative 64-entry DeepNyte

Use **pulse64** to reproduce the FIR selection. For the fastest sustained
independent product launch, also try **surge64**. Neither changes a
previous preset. The two FIR programs in registers, the compiled C
calls and the complete programs have separate measurement boundaries.

## Follow the features

[DeepWindow](../../../../rtl/DeepNyte/rv32i/src/main/scala/scabook/riscv/GenerateDeep.scala)
defines the presets. [Window and RiscvSpeculative](../../../../rtl/SpecuNyte/rv32i/src/main/scala/scabook/riscv/RiscvSpeculative.scala)
enforce compatibility and implement the scheduler. All rows have
four banks, a 64-counter direction predictor and direct jump targets.
Names count the entire physical register file, including the 32
architectural mappings. The sustained controls use a successor snapshot
and permit full-row exchange. The latter requires 16 extra names for
reserved and returning groups. Earlier 32-entry trials with 64, 68, 72
and 76 physical names measured free-list pressure separately from ROB
occupancy. A name count that worked on eight rows is insufficient here.

| Setting | ROB / names | Sustained | Product path | Indirect and recovery | Fixed ALU gap | Data path |
|---|---|---|---|---|---:|---|
| Retimed, Credit, Names72, Names76 | 32 / 64–76 | no | none | sequential | 4 | ordered |
| Sustained | 32 / 80 | yes | none | sequential | 4 | ordered |
| Both (`ras`) | 32 / 80 | yes | none | BTB-F32 + RAS8 | 4 | ordered |
| Stack, Ahead | 32 / 80 | yes | none | RAS8, then WB steering | 4 | ordered |
| Relay, Tag | 32 / 80 | yes | optional Tag Zmmul | RAS8 + Ahead | see Tag study | ordered |
| Flow32 (`mulflow`), Flow64 | 32 / 80, 64 / 112 | yes | four M4 | sequential | 4 | ordered |
| Pair64 | 64 / 112 | yes | M4 + adjacent pair | sequential | 4 | ordered |
| Paced | 32 / 80 | yes | four M4 | sequential | 4 | early read |
| Pstack, Pahead | 32 / 80 | yes | four M4 | RAS8, then Ahead | 4 | early read |
| Ptag, Plink | 32 / 80 | yes | four M4 | RAS8 + Ahead | 2, 1 | early read |
| Pqueue, Ptwin | 32 / 80 | yes | four M4 | RAS8 + Ahead | 2 | SQ8, one then two reads |
| Pslice, Pburst, Pfinish | 32 / 80 | yes | four M4 | RAS8 + Ahead | 2, 1, 1 | SQ8, two reads, EX1 age, then WB data at Pfinish |
| Carry64, Launch64, Pulse64, Surge64 | 64 / 112 | yes | four M4 | RAS8 + Ahead | 1 | complete Pfinish |

Gap denotes adjacent dependent grant spacing in clocks. Four M4 means
four local fully pipelined four-stage multipliers. Every new setting
keeps their bypass, WB reservations and five-clock MUL recurrence.
Each of 16 rows has four ROB positions and one slot in each issue
bank. Tags are seven bits. Eight split stores still hold independent
address and data readiness. Seven-bit store sequence numbers wrap at
128 and the eight-slot queue index wraps at eight. A younger load
may use an older store only with a valid age interval, complete
address proof and youngest covering data. Otherwise the binding
head service remains authoritative. See the [port contract](CUMULATIVE.md)
for the two independent physical reads, access permission, backpressure,
ordered stores, traps and redirect handling. A detected correction can
prepare fetch at WB. Only commit can confirm it and discard younger work.

Earlier alternatives are still accessible. On the earlier RV32I O1
inputs Both took an estimated 340.129 ms against Stack's 296.290 ms.
Ahead selects the stack-only control. Checkpoint repair excludes Relay.
The separate 32-entry Tandem, Scout and Coupled studies took 344.581,
295.393 and 338.910 ms against Tag's 241.358 ms. None of these
numbers predicts a Zmmul runtime. Pair64 links no pairs in either
register FIR schedule. Its two retirement spans match Flow64 at
871.8794 versus 760.3494 ps. The paired WB policy and private loads
have no combined implementation. This comparison leaves both controls
available and makes no general claim about fusion.

## Four steps from Pfinish

1. `carry64` (d305ac3) keeps Pfinish and changes `entries` from
   32 to 64. The 112 names include 16 spare names. In the capacity
   test an unresolved head load and 63 dependent writers fill the
   window. The test also checks wrap and a precise exception.
2. `launch64` (602ca54) samples both incoming sources on insertion.
   In `sourceMask`, sampled readiness can make a new occupant eligible
   immediately. In O3 FIR the number of attempts lacking proof against
   older stores rises from 43 to 447 and the call takes 11,101 clocks.
3. `pulse64` (3bdd911) stores a qualified short ALU name with each
   issue slot. A one-hot selection registers that tag. A nonzero tag
   must match a real short writer in register read. Other operations
   advertise zero. On insertion, a source can retain a matching short
   broadcast for one edge. Ordinary scoreboard readiness still goes
   through the old sampler. The issue mask always requires a live
   pending entry, and cleanup cancels the broadcast. The tags promise
   availability only. The existing EX1 bypass carries the data.
4. `surge64` (d47290d) also samples ordinary readiness of incoming
   products. It fills the independent stream's last hole. Earlier
   grants change the schedule of reductions and the occupations of the
   shared writeback slots. Interleaved FIR needs 147 empty retirement
   clocks instead of 69. Retain it as a throughput control.

The first Launch64 draft referenced the parent before initialization.
The first Pulse64 draft collided with the EX1 tag name. Neither draft
provides measurements. The steps above identify the corrected revisions.
Use d47290d for the integrated Chisel and regenerate all four presets.

## Reproduce

Follow [the product prerequisites](../d7mul/README.md) and the
[LSU setup](README.md). Run from the repository root. Supply a scratch
directory `R` outside the source tree. Use absolute paths.

```sh
set -eo pipefail
Z=$PWD/tests/sim/issue_study/d7mul
L=$PWD/tests/sim/issue_study/lsu
mkdir -p "$R/bin"
c++ -O3 -std=c++17 -Wall -Wextra "$Z/check.cpp" -o "$R/check"
for c in flow64 carry64 launch64 pulse64 surge64; do
  bash tests/sim/check_window.sh "$c"
  ln -s "$PWD/tests/sim/build/${c}_sim" "$R/bin/$c"
  python3 -B "$Z/products.py" "$R/bin/$c" "$R/check" "$R/run/$c/products" --units 4
  if [ "$c" != flow64 ]; then
    LSU_OUT="$R/micro/$c" bash "$L/fixtures.sh" "$c"
    LSU_OUT="$R/probes/$c" bash "$L/cumulative.sh" "$c"
    python3 -B "$Z/check_carry.py" "$R/run/flow64/products/products.csv" \
      "$R/run/$c/products/products.csv"
  fi
done
```

The gate runs sbt tests, Verilator lint, 40 RV32I and four Zmmul ELFs
with Spike, the wait replay and directed programs. The memory tests
cover 0, 6 and 19 wait settings, plus ordered-only operation in the
fixtures. The unmodified mixed program can overlap the store at
0x80000220 with reads at 0x80000300 and 0x80000304. In the zero-wait
Pulse64 run these launch at clock 139. Port zero takes the store at
142 and the first load retries at the head at 158. Port one succeeds
at 142 and the second load retires at 160. Each denied ROI read must
have a reason and its own ordered acknowledgement. An extra isolated
program adds 128 NOPs before the bandwidth probe. In both paired ROIs
the checker requires 64 consecutive grants of two and matches each
physical success to its own grant three clocks earlier. The two programs
have separate Spike references. The variable waits check architectural
results and progress on the second port.

| Setting | Independent MUL | Interleaved | Sliding | C O1 | C O3 |
|---|---:|---:|---:|---:|---:|
| Flow64 | 1,024 | 2,053 | 2,575 | 24,619 | 24,364 |
| Pfinish | 1,279 | 2,818 | 3,583 | 8,090 | 8,476 |
| Carry64 | 1,025 | 1,861 | 2,138 | 6,880 | 6,188 |
| Launch64 | 1,024 | 1,939 | 2,138 | 12,636 | 11,101 |
| Pulse64 | 1,025 | 1,861 | 2,138 | 6,387 | 6,188 |
| Surge64 | 1,024 | 1,939 | 2,138 | 7,068 | 6,201 |

The first three columns count inclusive retirement clocks over
4,096 or 7,168 instructions. The C columns use the original call
boundaries for the 1,024-output filter. `fir.py --observe` adds
attempt counters. Pulse64 restores 3.852 interleaved IPC. At its
mapped internal 1,086.0756 ps, that takes 2.021 microseconds.
Flow64 takes 1.561 microseconds at 760.3494 ps. Pulse64 wins the
compiled calls here at 6.937 and 6.721 microseconds. These ASAP7
RVT TT setup estimates exclude external RAM, wires and clock trees.
Use the [mapping flow](../../../../physical_design/asap7/) for the
register and interface paths separately.
