# DeepNyte RV32I

For [packed instruction credits, pooled issue and validated read bypass](../../../tests/sim/issue_study/lsu/PACKED64.md), start from Pivot64.

For [checkpoint recovery, adjacent retirement and read-port routing](../../../tests/sim/issue_study/lsu/REJOIN64.md), start from [Spark64](../../../tests/sim/issue_study/lsu/STRIDE64.md).
For 16 ROB rows with the four product lanes, RAS, short integer bypass and
two load ports, see [Pulse64 and its matched controls](../../../tests/sim/issue_study/lsu/CARRY64.md).

See the [cumulative return, bypass, store queue and dual-read experiments](../../../tests/sim/issue_study/lsu/CUMULATIVE.md) for the combined Zmmul configurations.
For the optional RV32I + Zmmul load/store experiments, see [Rapid, Swift and Paced](../../../tests/sim/issue_study/lsu/README.md).

For the optional Flow32 F/D design, see [DeepNyteFp and its checks](../../../tests/sim/deepfp/README.md).

For the optional single shared product pipeline see the [D7 Zmmul experiment](../../../physical_design/asap7/D7MUL.md).

DeepNyte takes the [four-wide, 32-entry design](../../QuadReorderNyte/rv32i/README.md)
and changes two register boundaries. Both machines fetch four words, use
four integer pipelines, a 64-entry physical register file, a 64-counter
bimodal predictor, an eight-row ROB and the same single ordered data port.
They run one thread. All SpecuNyte ISA and scratchpad restrictions apply.

See the [physical register capacity experiment](../../../physical_design/asap7/CREDIT.md)
for the selectable settings, directed streams and measured timing tradeoffs.

## Why these two cuts?

The default mapped QuadReorderNyte path started at the completion-array
read address and ended at the fetch PC. The path included choice of the
oldest result, permission to retire and redirect recovery. Its setup
estimate was 3.9231 ns. A second ABC script exposed a different weakness.
The free bitmap fed four serial priority selections and then map updates.
That register path took 5.5788 ns. The corresponding instrumentation output
took 6.1621 ns. Mapping choices matter, so compare only like flows.

| Stage | Work |
|---:|---|
| 1 | Fetch a packet and predict the next PC |
| 2 | Decode instructions and identify actual sources |
| 3 | Reserve physical names from both ends of the free list |
| 4 | Look up and bypass architectural mappings in packet order |
| 5 | Dispatch into the banked window and record the preceding store |
| 6 | Wake and select the oldest ready operation per bank |
| 7 | Read the physical operands |
| 8 | Execute, generate addresses and resolve control |
| 9 | Write back results, forward covered loads and wake dependents |
| 10 | Register completion data and valid bits for two possible heads |
| Commit | Retire an ordered prefix, serve memory and recover precise state |

**Reservation.** A parallel prefix scan records whether a group contains
at least one or at least two free names. Merging groups adds a second
name if both contain one. Scanning in both directions finds the lowest
two and highest two names in parallel. Accepting a packet requires at
least four free names, so the pairs cannot overlap. Only writing lanes
reserve a name. Backpressure holds packet and candidates together.
Recovery discards outstanding reservations and restores the committed map
and free names, including the retiring prefix.

**Reading ahead.** The next cycle may continue a partially retired row
or start the next row. Read both rows and their completion bits in
parallel. Select the saved result based on head movement. A lane also
needs its current live bit. Thus a retired prefix cannot reappear and a
write arriving at the sampling edge waits for a later snapshot. No
extra memory port is visible outside the processor.

There are ten stages through the completion read, then independent
in-order commit. The added registers separate the two measured paths.
A misprediction still recovers at retirement, so the longer pipeline
charges two more empty retirement cycles on the directed loop.

## Check the comparison

From this project run `sbt 'runMain scabook.riscv.GenerateDeep' test`.
Use [the same 22 images and toolchain](../../DuoIssueNyte/rv32i/STUDY.md).
From the repository root, after the original width study, run

```sh
for name in specu pair32 quad32 quad64 deep; do
  tests/sim/check_window.sh "$name"
  python3 tests/sim/issue_study/window.py "$name"
  tests/sim/issue_study/map_window.sh "$name" --direct
  python3 tests/sim/issue_study/report_window.py "$name" --direct
done
```

The ELF gate uses `--processor deepnyte` and requires the same 40 Spike
comparisons at immediate and variable latency. The Chapter 19 run uses
the byte-window scratchpad. It checks the result, retired count and
SHA-256 of the entire seven-word architectural stream for each image.

The direct mapping option selects the checked-in window.abc sequence
for every design and stores results in synth-preview-NAME. It runs
structural hashing, ABC technology mapping and buffering. Omit the flag
from both commands for the longer default optimization flow in synth-NAME.
Both use Nangate45 typical, a 10 ns constraint, ideal clock, zero I/O delays,
0.05 ns input transition and 5 fF output load. Memories inside the core
are built from registers and gates. The scratchpad is external. The report
separates register-to-register and worst overall paths, including output
ports. Unused two-wide counter bits must be tied low if OpenSTA reports
them as unconstrained. A clock estimate multiplied by measured IPC gives
a pre-layout throughput estimate. It excludes routing, a clock tree and
external memory timing.

See [registered writes and parallel commit qualification](../../../physical_design/asap7/RETIMING.md) for the optional `retimed` setting and its matched timing and execution tests.

## One issue grant for two call instructions

See [D7 call fusion](../../../physical_design/asap7/FUSION.md) for the
optional `fusion` and `fusion2` generators, precise link retirement, measured
call opportunities and the cost of the additional completion write.

## Reusing the address of an indexed load

The separate [indexed experiment](../../../physical_design/asap7/INDEXED.md)
keeps both retirement points and skips a dependent issue grant for a
same-packet ADD followed by a zero-displacement load. Compare with
`drain`. Call fusion stays off in both.

## Retiring successive ROB rows

The [retirement study](../../../physical_design/asap7/RETIREMENT.md)
starts from D7 (`drain`). Use `stream` to select the next row on
actual pop. Use `sustained` to register permission to replace a full
row and cover the delay in releasing physical names. The latter has
80 physical registers. Both keep eight ROB rows and disable fusion.

See the [fixed-latency wakeup and two-age bypass](../../../physical_design/asap7/RELAY.md)
for the selectable settings, directed streams and measured timing tradeoffs.

## Chaining predicted fetches and previewing scratch loads

The [packet study](../../../physical_design/asap7/BLOCKS.md) compares
`tandem`, `scout` and `coupled` against `tag`. All keep four issue banks
and in-order retirement. Read the private scratch RAM contract before
enabling the optional preview input.

## Optional RV32I_Zmmul configurations

Use `bash tests/sim/check_window.sh d7mul` or
`bash tests/sim/check_window.sh mul4` from the repository root.
[One shared unit](../../../physical_design/asap7/D7MUL.md) and
[four pipelined units](../../../physical_design/asap7/MUL4.md)
are separate D7 experiments. Both implement the four integer products.
They leave division in software. See the
[matched study instructions](../../../tests/sim/issue_study/d7mul/README.md)
for the tests, programs, measured cycles and ASAP7 TT estimates.

## Timing the packed scheduler

The four timing trials keep Span64 as the control. Select one name in
`GenerateDeep` or pass it to `tests/sim/check_window.sh`. All use one
four-wide RV32I + Zmmul thread, 64 instruction slots, 112 physical names,
a 16-word fall-through queue, 512 × 4 counters with ten history bits,
an eight-entry return stack, redirect checkpoints, four four-stage product
pipes, eight store tickets, two nonbinding read paths and the adjacent
lane-zero to lane-three logic bypass. Each instruction keeps its own
retirement credit. All four new settings register the response to each
private read and all eleven potential physical register writes.

| Preset | Compare with | Selection before the two-load quota |
| --- | --- | --- |
| `span64` | Earlier control | Four oldest in the full pool, consumer can issue during address generation |
| `arc64` | Span64 | Same pool, consumer can issue during the read request |
| `bay64` | Arc64 | Oldest in each of four 16-slot stripes, then sort the winners by age |
| `cove64` | Bay64 | Same stripes, compute earlier-stripe predicates beside local selection |
| `quay64` | Arc64 | Same full pool, parallel prefix of saturated counts from eight-slot segments |

In `PackedConfig`, `pooled` enables ordered lane assignment. With
`striped` the inputs to that ordering are restricted to four winners.
`parallelRank` changes how their positions are computed. `prefixRank`
uses a different full-pool implementation. The load grant interval on
successful dependent reads changes from one clock in Span64 to two in
these trials. This is distinct from a one-clock dependent integer grant
and a five-clock dependent product grant.

### The replay boundary

The request tag may wake a consumer. Its execution sees a registered
response that carries the matching slot, destination, payload, validity
and success. An unsuccessful consumed offer annuls the entire execution
beat. Replay restores the previous grant mask and partially collected
store fields, and clears the fast destinations. A denied read remains
a binding operation at retirement. Quay64 allows early tag comparisons
before the current redirect check. A redirect prevents grant acceptance.
The slot kill check still protects every data write and completion.
A newly allocated physical name has its readiness cleared.

Private reads require explicit permission and an ordinary side-effect-free
scratch address. A store never retires before binding acknowledgement.
The primary port prioritizes an ordered operation. All private failures
defer to ordered resolution. These rules exclude speculative MMIO.
The extra staged writers feed both execution and retirement until the
physical file receives the data. They do not increase retirement width.

### Reproducing a trial

Run from the repository root with the documented simulator and RISC-V
toolchain on PATH. The first command includes fresh sbt generation,
Verilator lint, the Scala precision tests and the 40 integer plus four
multiply cases against Spike with and without memory waits.

```bash
core=quay64
bash tests/sim/check_window.sh "$core"
LSU_OUT="$PWD/tests/output/$core/waits" bash tests/sim/issue_study/lsu/fixtures.sh "$core"
LSU_OUT="$PWD/tests/output/$core/ports" bash tests/sim/issue_study/lsu/cumulative.sh "$core"
# Set ASAP7_LIB and ASAP7_OUT as described in physical_design/asap7.
bash physical_design/asap7/map.sh "$core" RiscvSpeculative "rtl/DeepNyte/rv32i/generated/$core"
bash physical_design/asap7/sta.sh "$ASAP7_OUT/$core"
```

See [the timing experiment](../../../physical_design/asap7/PACKED_TIMING.md)
for the comparison boundaries and source revisions. The clock proxies
exclude the RAM environment, placement, interconnect and clock trees.

### Testing instruction supply at fixed four-wide retirement

The next two **IPC experiments** start from `span64`. They retain its 64
instruction credits, 112 physical names, age-ordered selection, speculative
load wake and repair, eight-store queue, two data read paths, four pipelined
products, folded direction predictor, speculative return stack and precise
retirement. Select one by name. No default changes.

* `braid64` adds a second independent four-word instruction read. A
  512-entry tagged table guesses the successor of the first packet, with
  a sequential guess on a miss. The first packet's actual prediction
  must agree before any extra word can enter the 16-word queue. A stale
  read, including a fetch error, cannot become an architectural fault.
  A fault from an accepted continuation still travels with its instruction.
* `knot64` keeps both reads. After the ordinary grants, otherwise idle
  lanes 2 and 3 may consume the two integer results on lanes 0 and 1 on
  the same edge. Both input tags must match ready or supplied operands.
  The load quota still applies. Every consumer has its own destination,
  fault status and retirement slot. This is one forwarding step.

Both require the extended instruction interface. Eight available instruction
words do **not** give eight decoders or eight retirements. The extra read
bandwidth and combinational forwarding have real costs. No clock is
inferred from earlier mapped designs.

```bash
for core in braid64 knot64; do
  bash tests/sim/check_window.sh "$core" || exit 1
  LSU_OUT="$PWD/tests/output/$core/waits" bash tests/sim/issue_study/lsu/fixtures.sh "$core" || exit 1
  LSU_OUT="$PWD/tests/output/$core/ports" bash tests/sim/issue_study/lsu/cumulative.sh "$core" || exit 1
done
```

The tests in `PackedPrecisionSpec.scala` cover a stale second packet and
an accepted continuation. Keep the register-resident, sliding and compiled
FIR kernels separate from each other and from the two GU100 input sets.
