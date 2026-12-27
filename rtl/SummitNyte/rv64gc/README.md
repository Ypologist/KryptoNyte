# SummitNyte RV64GC

A Chisel experiment in how much independent work a wide RISC-V instruction
stream can use. The architectural control, direct-memory issue experiments,
spatial hierarchy and protection model have distinct checks. All use RV64GC.
There are no special simulator instructions.

[Terrace](../../../tests/sim/summit/TERRACE.md) connects Crest and the
protected hart to banked, write-back caches and split translation buffers.

[Confluence](../../../tests/sim/summit/CONFLUENCE.md) shares eight execution slots dynamically
between two hardware threads and retains Crest Twin as a fixed-split control.

[Relay8](../../../tests/sim/summit/RELAY.md) adds independent checks of
stable-load values and store names before retiring speculative work.
See [the resource audit](OLYMPUS.md) for the boundaries of this comparison.

## Reproduce a stage

Use the repository root, Python 3, JDK 25, sbt 1.12.9, Verilator 5.032,
a C++17 compiler, Clang and LLD 21.1.8, RISC-V GNU binutils, Spike 1.1.1-dev
and dtc. The scripts verify or fetch Berkeley HardFloat at
[269c45f](https://github.com/ucb-bar/berkeley-hardfloat/tree/269c45fb57d39e6f9ffa9470b649a4cab978736e).
Set HARD_FLOAT to that clean local checkout for offline use. Chisel 7.15.0,
Scala 2.13.18 and firtool 1.158 were used. Run the Scala generator directly
from this directory with `python3 prepare.py` followed by
`sbt "runMain scabook.riscv.GenerateSummit flight"`. Keep build, target
and generated outputs local.

```sh
p=rtl/SummitNyte/rv64gc
v=tests/sim/summit
out="$p/build/probes"
bash "$v/build-wide.sh" flight
bash "$v/build-wide.sh" paired
bash "$v/build-wide.sh" split
f="$p/build/flight/VSummitSystem"
g="$p/build/paired/VSummitSystem"
s="$p/build/split/VSummitSystem"
python3 "$v/lookahead.py" "$out/lookahead" "$g" "$s"
python3 "$v/regression.py" --sim "$f" --out "$out/flight"
python3 "$v/stress.py" "$out/stress" "$f" "$g"
python3 "$v/recurrence.py" "$out/rec" "$f" "$g"
bash "$v/fma.sh" "$out/fma" "$f" "$g"
python3 "$v/targets.py" "$out/targets" "$f" "$g"
python3 "$v/faults.py" "$out/faults" "$f" "$g"
bash "$v/build-spatial.sh" hierarchy
bash "$v/build-spatial.sh" spatial
bash "$v/build-spatial.sh" twin
one="$p/build/hierarchy/VSpatial"
two="$p/build/spatial/VSpatial"
twin="$p/build/twin/VSpatial"
python3 "$v/banks.py" "$one" "$out/banks"
python3 "$v/pair.py" "$two" "$out/pair"
python3 "$v/share.py" "$out/dot" "$one" "$two"
python3 "$v/twin.py" "$out/twin" "$twin"
python3 "$v/fence_i.py" "$out/fence" "$one" "$two" "$twin"
```

A proposed stack can have independent test commits in its lower branches.
For the full Spike list, both directed control images, firmware, workload
builder and the LP64 checksum fix, use the
[control verification directory](https://github.com/Ypologist/KryptoNyte/tree/cbaa4b78ea8755d3b45014d5e6630780af0a1cad/tests/sim/summit)
in a separate checkout. Use its `regression.py` with the **absolute** path
to the simulated preset. For locked-region tests use the
[protection test revision](https://github.com/Ypologist/KryptoNyte/tree/ed55c461bc3db7efa5d2e9a575a90b683be87d45/tests/sim/summit).
Those commits do not change the speculative datapath. All references in
this guide are proposed development revisions. The textbook pin is unchanged.

| Script in tests/sim/summit | Preset | Architectural boundary |
|---|---|---|
| build.sh | hart | Serial control with M/S/U, floating point, Sv39, traps and interrupts |
| build-protected.sh | protected | Same interface with 16 PMP entries and selectable A/D policy |
| build-protected.sh | piped, flight-hart | Single-issue FP cuts (Cut, Capture) |
| build-wide.sh | small, wide, large | 160, 320, 640 positions and one serialized FP path |
| build-wide.sh | six | Six tagged FP arithmetic resources at 320 positions |
| build-wide.sh | flight, paired | Retimed assist, parallel prefix, delayed training, optional second prediction |
| build-wide.sh | split | Paired with an elastic prediction cut and a checked 64-entry packet-successor table |
| build-spatial.sh | hierarchy | Eight slots, one context, sector caches |
| build-spatial.sh | spatial, twin | Two four-wide slices, shared data banks, three fast FP paths per slice on Twin |

## What is being modeled

The resource labels come from NVIDIA's
[Olympus guide, DP-12531-001v0.7, pp. 7–9](https://docs.nvidia.com/olympus-cpu-core-software-optimization-guide-dp12531-001v0-7.pdf)
and [Vera guide](https://docs.nvidia.com/dccpu/vera-perf-tuning-guide/vera-cpu-and-superchip.html).
Ten MOPs and five per spatial thread describe that vendor front end.
Here an issue position handles one RISC-V instruction. Eight slots, 320
ROB positions and the possible 14–16-stage budget are design hypotheses.
In this implementation the fetch scan, packet queue, rename/enqueue,
operand read/selection/execute and oldest-row retire are the main boundaries.
Lanes can wait for a producer, a grant, an iterative unit or older work.
The FMA path inserts seven execution registers plus tagged writeback.
A longer uniform pipeline needs further circuit evidence. A ten-slot row
would also require replacing the power-of-two lane encoding.

| Function | RISC-V operation or sequence | Implementation and limits |
|---|---|---|
| I0–5 and simple logic in M0–1 | Integer arithmetic including word results | Up to eight. Simple ADD chain measured one clock between results. RV64 W operations sign-extend. |
| M0–1 | MUL, MULH, MULHU, MULHSU, MULW | Two pipelined products per clock, four cuts and five-clock MUL chain. MUL plus ADD retires as two instructions. |
| M0–1 | DIV, DIVU, REM, REMU and W versions | One iterative divide per group, 64 or 32 iterations. DIV and DIVW chain gaps 65 and 33. A pending quotient can overlap an independent product. |
| B0–3 | Bxx, JAL, JALR | Four grants compete for the eight issue slots. No implicit condition flags. |
| L0–3 | Integer loads | Four transfers per retiring prefix from distinct banks. A register index plus base requires address arithmetic first. |
| Two address/data pairs | Integer stores | Two transfers. Each pair is gathered together. Address and data do not issue independently. |
| V0–5 | F/D add, subtract, multiply and four fused multiply-add forms | Six scalar paths on Six and Flight. One admission per pipe per clock, seven execution edges, tagged writeback at edge eight. FMA chain gap eight. |
| Other FP and system operations | Division, square root, moves, conversion, comparison, FP loads/stores, AMO, CSRs, traps, MMIO | Drain or abort to the precise path. No simultaneous extra arithmetic grant from the fallback. |
| SVE and Arm predication | No corresponding RV64GC vector operation | Vector work would require another ISA configuration. |

The hardware accepts legal operations from FIFO heads. Position j competes
with positions sharing j modulo the number of corresponding units. The oldest
ready claimant wins. Paths in the table share the issue ceiling. Independent
peak rates cannot be added. A 64-instruction dependent probe checks all
63 intervals at retirement. Initiation limits, execution latency and the
time between dependent retirements are different quantities.

### Parameters and storage

See `src/main/scala/scabook/riscv/Config.scala`. Fetch, decode, rename and
dispatch are separate upper bounds on a common packet. The minimum applies.
Issue and retirement have their own limits. A row holds a power-of-two number
of instructions per context. ROB rows themselves need not be powers of two.
The ring uses explicit wrap and a carry. The standard sweep gives 20, 40
and 80 rows, with 16 queue positions per lane and 96 total memory credits.
The result file is indexed by ROB row and lane. PRF is an allocation budget
above the 32 integer names per hart. The FP and integer committed files
are separate. Reducing the budget limits usable rows. Increasing it above
one result per ROB slot creates no additional locations. No free-list
scaling or independent SRAM timing is implied.

Each spatial hart owns 160 positions, four integer slots, 64 issue positions,
48 memory credits, a predictor, translation state, maps, CSRs and its own
precise control. It has two branch resources, one complex group, two load
and one store grants. Idle reservations stay with the owning hart. Shared
banks arbitrate among both streams. There is no dynamically transferable
issue quota.

### Ordering, rollback and memory

* Up to 16 unretired branches per context. A four-packet queue decouples
  prediction from intake. A 256-entry two-bit table and PC-tagged indirect
  targets train from the oldest qualifying retired branch in a group.
  Paired can follow a second transfer only when slot zero targets bytes
  inside the returned packet. A 32-bit instruction split at byte 30 refetches.
* The committed map is the recovery checkpoint. An older redirect retires
  its prefix, cancels younger queues and results and restarts at the correct
  PC. Errors force a precise retry from the surviving boundary. An interrupt
  cancels uncommitted work before taking the trap. Tests exercise pending
  effects and rollback. This does not implement early speculative map restore.
* The LSQ consists of memory credits and ordered address/data/result fields
  within ROB positions. DRAM previews from the oldest row may fill read
  sectors. Stores need committed-prefix permission. Consumption of loads
  is also ordered, with no arbitrary search beyond unresolved stores.
  CSR, AMO, translation, active reservations and device accesses use the
  serialized control. See the guarded presets below for the separate whole-aperture PMP check.
* The spatial hierarchy is a simulation model. Four-way 64 KiB instruction
  storage is split by context. Eight shared banks hold a six-way 96 KiB
  data L1 and an eight-way 2 MiB L2. Data misses transfer 8-byte sectors.
  Each bank has one demand lookup, two coalescing miss records and a
  one-entry write-through buffer. The L2 shares the miss machinery.
  The I-side fills one line at a time per context. The I and L2 MSHR
  parameters are budgets. More ports require new arbitration and storage.
  Aligned committed ordinary RAM transfers are assumed infallible on this
  hierarchy. Inject errors on the direct RAM interface with `faults.py`.
* Linux with address translation uses the precise path. Distinguish the
  two-control SMP test from simultaneous speculative grants on the spatial
  design. A boot demonstrates a path through the OS, not general ISA coverage.

See [reference and experiment checks](../../../tests/sim/summit/EXPERIMENTS.md)
and [timing reproduction](../../../physical_design/summitnyte/README.md).

## Combining protection and speculation

`guarded` adds PMP to Flight. `guarded-twin` adds the same check to
Twin, including the two private precise controllers and the shared
banked hierarchy. A protection change cannot retire in the speculative
engine. Before entering that engine, the hart has to establish one
of these sufficient conditions.

* The machine is in M mode with no active PMP regions.
* Rule zero covers every byte of the 256 MiB DRAM aperture. It allows
  R, W and X, or the hart is in M mode and the rule is unlocked.

Check both ends of a single interval. Two successful per-address checks
against different rules could miss a higher-priority hole in the middle.
For TOR the exclusive limit must exceed the final word. A NAPOT
range has to match both endpoints with a single mask. An otherwise
legal access under a more complicated layout uses the precise path.
This trades possible parallelism for a short permission check. Never
use two endpoints to certify the union of several rules.

The existing exclusions for active data privilege override, translation,
reservations and devices remain in force. Whole speculative fetch beats
must fit in the aperture. A compressed instruction in the final two bytes
runs on the precise path. Store permission does not dispense with the
retiring-prefix check. This is an architectural isolation test and
makes no microarchitectural side-channel claim.

Build from the repository root. CONTROL points to the control verification
checkout linked above, which supplies the unchanged sv39.S fixture.

```sh
p=rtl/SummitNyte/rv64gc
v=tests/sim/summit
bash "$v/build-wide.sh" guarded
bash "$v/build-spatial.sh" guarded-twin
f="$p/build/guarded/VSummitSystem"
g="$p/build/guarded-twin/VSpatial"
python3 "$v/guard.py" "$p/build/permissions" "$f" "$g" \
  --resources "$CONTROL/$p/src/test/resources"
python3 "$CONTROL/$v/sweep.py" "$f" "$REF" "$p/build/guard-signatures" \
  --limit 25000000 -j 2
```

guard.py compares twelve programs at two wait settings on both tops.
A 32-instruction probe observes eight or four retirements on one edge
under a uniform grant. It sees only one per edge when the region is
short, even if all tested addresses fit the short grant. A locked
read-only region over the *entire* test RAM would also deny the test's
completion store. Test locked denials with the separate protection
fixture and keep its mailbox outside the denied region.

The supervisor test starts with an explicit permission grant for both
fetch and page-table reads. Starting the original control program on
an implementation with PMP leaves all regions off, so supervisor
execution faults before the intended store-page-fault test. The short
entry sequence adds seven retirements, making 139 through completion.
The separate guard.S fixture restricts a higher-priority region between
two supervisor intervals. The handler checks the older word, the saved
PC and address and the younger word before it resumes. It then verifies
the younger write and restores the broad grant. There are 206 matching
retirements, three supervisor calls and exactly one store access fault.

## Cumulative packed scheduling

[Crest](CREST.md) carries the validated DeepNyte instruction-supply,
rename, scheduling and recovery techniques into RV64GC. It has its own
per-instruction scheduler. Use `crest4` and `crest8` for direct-memory
scaling, and `crest-twin` for the separately measured, shared hierarchy.
Use the existing `paired` preset for the older queue-head comparison.
