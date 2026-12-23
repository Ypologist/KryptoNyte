# Shortening the two-wide recovery path on ASAP7

The [original combined build](https://github.com/Ypologist/KryptoNyte/tree/b8abb23f9449ae780e3b95c0ab52769bee63eb6f/rtl/SpecuNyte/rv32i)
selects the two oldest ready instructions and redirects during execute.
On the [matched ASAP7 flow](README.md), its longest path after global
routing ran from execute instruction bit 2 to physical register 8 bit 29.
The branch and fault checks fed circular priority selection, another
age comparison for each live slot and the cancellation of younger writes.

The [balanced build](https://github.com/Ypologist/KryptoNyte/tree/0d9c8ed47efcd3dd569a5c15def31fdcacfe028f)
keeps the two ports, eight two-slot ROB rows, 48 physical registers,
64 prediction counters, one ordered memory port and the same pipeline.

* Register read constructs one 16-bit inclusive age mask per grant. It
  also records three facts per grant, namely a decoded fault, whether the
  direct target is misaligned and whether the instruction is JALR.
  These 38 bits travel with the operand registers.
* An in-flight instruction cannot retire before its own execution. A head
  advance can therefore remove only older entries. Full rows cannot be
  replaced on the same edge that makes space in a full buffer. A stale
  prefix bit for a retired slot cannot authorize a new write.
* Execute tests direction and low address bits alongside the ALU. Unified
  grants arrive in increasing age order. An exception or miss on the first
  port blocks a correction by the second. Each port checks previously
  discovered faults against its registered prefix. A fault at commit wins.
* The winning prefix kills younger operations. The existing checkpoint,
  lane-one undo, surviving-name accounting, store tracking, predictor training
  at retirement and full ALU exception record remain in use. Only commit
  can expose a store. Simulation assertions compare the fast decision and
  every live survivor with the original circular arbitration.

## Reproduce the comparison

Use the exact [Chapter 19 inputs](README.md#recreate-the-inputs) and the
[control runs](../../rtl/SpecuNyte/rv32i/CONTROLS.md). Preserve
`combined.json` and the earlier generated directories at their recorded
revisions. From the KryptoNyte root at the balanced revision, set the
same `BOOK`, `PD`, `ASAP7_OUT`, `ASAP7_LIB`, `ORFS`, `scratch` and generator
paths as for those runs. Use a clean output directory for the new design.

```bash
set -eu
(cd rtl/SpecuNyte/rv32i && sbt test)
tests/sim/check_window.sh balanced
JOBS=6 python3 tests/sim/issue_study/window.py balanced
cmp tests/sim/build/study/{combined,balanced}.json
export BALANCED="$PWD/rtl/SpecuNyte/rv32i/generated/balanced"
"$PD/map.sh" balanced RiscvSpeculative "$BALANCED"
"$PD/sta.sh" "$ASAP7_OUT/balanced"
"$PD/study.sh" check
python3 "$PD/report.py" "$ASAP7_OUT" "$ASAP7_LIB" --balanced \
  --lef "$ORFS/lef/asap7sc7p5t_28_R_1x_220121a.lef" \
  --study "$PWD/tests/sim/build/study" > "$scratch/mapped19.csv"
for name in combined balanced
do
  dir="$scratch/pair/$name"
  GLOBAL_ONLY=1 THREADS=2 "$PD/route.sh" "$ASAP7_OUT/$name" "$dir"
  (cd "$dir" && MAPPED="$ASAP7_OUT/$name" openroad -threads 2 -no_init \
    -exit "$PD/replay_global.tcl" > replay.log && cmp route.guide replay.guide)
done
python3 "$PD/physical.py" "$scratch/pair/"{combined,balanced}
```

With `BALANCED` set, a fresh `study.sh` run also maps this design after
the original 18. For the comparison above we reused the verified combined
reports and generated only the additional design.

## What stayed identical?

All five SpecuNyte sbt suites passed. Verilator lint passed. The same 40
strict RV32I programs matched Spike signatures and ordered retirements
with immediate response and again with variable waits. Five directed
ELFs, each at both latencies, reproduced the original execution traces,
retirement records and signatures byte for byte. The directed cases include
signed and unsigned branches, taken and untaken misaligned targets, an
older alignment fault beside a younger fetch error, wrap, overlapping
redirects, aliasing stores, tag reuse and delayed faults.

Two runs of each of the 22 direct-memory inputs matched every counter, result and
ordered retirement digest. Both designs retired 236,802,283 instructions
in 365,525,529 cycles. The geometric mean of the 22 IPC values is
0.658629. The complete JSON has SHA-256
`77229f9098993c2d8cc1a4fdc53fba05915ed555d87df444d24ae1c6214b78ad`.
These checks apply to the tested environment. They provide neither
formal equivalence nor ISA certification.

## What changed in the physical estimates?

ASAP7 RVT TT, 0.70 V, 25 °C. The 1,000 ps test clock, 50 ps input
slew, zero I/O delays, 2 fF output loads, register arrays, visible
observation pins and external memory boundary match the [baseline](RESULTS.md).
Two new syntheses produced the same netlist and mapped path reports.
The original 18 rows reproduced exactly from their saved inputs.

| Build | Cells | Flops | Mapped area (µm²) | Mapped (ps) | Placed (ps) | CTS (ps) | Global (ps) | Global cell area (µm²) |
|---|---:|---:|---:|---:|---:|---:|---:|---:|
| combined | 142,135 | 11,766 | 12,188.27 | 3,116.042 | 5,413.309 | 5,430.083 | 5,743.919 | 12,946 |
| balanced | 142,547 | 11,804 | 12,236.05 | 1,775.002 | 3,751.430 | 3,777.440 | 3,942.631 | 12,971 |

| Build | Mapped MHz | Mapped M inst/s | Global MHz | Global M inst/s | Global setup slack (ps) | Hold, all / internal (ps) | Slew failures |
|---|---:|---:|---:|---:|---:|---:|---:|
| combined | 320.9 | 211.4 | 174.1 | 114.7 | −4,743.919 | −11.444 / +56.804 | 346 |
| balanced | 563.4 | 371.1 | 253.6 | 167.1 | −2,942.631 | −6.553 / +55.555 | 385 |

Each period is 1,000 ps minus worst setup slack, including I/O. Here
the worst path is internal in both designs. Divide 1,000,000 by that
period in ps for a frequency estimate in MHz. Multiply by unrounded
geometric mean IPC for the rate estimate. The new design gains 75.55%
in mapped rate for 0.39% more mapped cell area. With estimated global
wire loads it gains 45.69% for 0.19% more cell area. The original
`unified` design still gives about 173.8 M inst/s at global routing.

| Global register destination | Combined (ps) | Balanced (ps) |
|---|---:|---:|
| Control | 4,705 | 2,962 |
| Rename | 4,905 | 3,130 |
| Issue/read | 5,169 | 3,523 |
| Writeback | 5,744 | 3,943 |

All four maxima now start at the lane-zero completion read address.
The longest ends at physical register 11 bit 0. Before placement it
started at the ROB head and ended at register 7 bit 8. A useful next
experiment would predecode completion validity and causes close to the
head, retaining commit priority over younger write enables. Recheck the
write path and slew before deciding whether another stage would help.

Replaying both clock-tree databases reproduced the guides, setup and
hold slack. The balanced route had zero global overflow and connected
VDD and VSS. Both negative minimum slacks originate at reset. Internal
hold is positive in this corner. Global RC is an estimate. Neither
member of this pair has a detailed route or extracted parasitics here.
The setup, input hold and slew failures preclude a clock-closure claim.
