# DeepNyte instruction credits

These opt-in RV32I + Zmmul experiments extend the questions in
[Pivot64](REJOIN64.md). They preserve its original generator. Source lives in
[PackedDeep.scala](../../../../rtl/DeepNyte/rv32i/src/main/scala/scabook/riscv/PackedDeep.scala).
The arguments to [GenerateDeep](../../../../rtl/DeepNyte/rv32i/src/main/scala/scabook/riscv/GenerateDeep.scala)
select elaboration-time configurations. There is no workload-specific path.

## What changes

The common machine is one hart with up to four admissions, grants and
retirements per edge. It has one four-word fetch port, an eight-entry return
stack, direction prediction, early correction, a 16-word predicted instruction
FIFO, two private reads, one binding port, eight store tickets, four
independent four-stage product lanes and next-grant short ALU bypass.
Read and write arbitration share the primary port. A singleton private
read uses the spare port. The LSU does not add a third memory port.

| Setting | Parent for comparison | Deliberate change | Chisel revision |
| --- | --- | --- | --- |
| ribbon64 | pivot64 | Allocate, recover and retire individual slots in a new packed pipeline | 2d15a37 |
| weft64 | ribbon64 | Retain a third or fourth competing load in the issue window | 690d1f7 |
| dash64 | weft64 | Enable selection on a validated response, five to two clocks | 690d1f7 |
| step64 | dash64 | Continue after one acknowledged store | fa547ba |
| pool64 | step64 | Select the oldest four ready candidates across the entire ring | 2d15a37 |
| pool128 | pool64 | 128 slots and 176 names, unchanged store queue | 9f545a9 |
| line64 | step64 | Register the cut identity and PRF writes with bypass, three-clock loads | 2d15a37 |
| silk64 | line64 | Provisional tag selection, local veto before grant, two-clock loads | 8724b37 |
| flight64 | pool64 | Register the cut, predict read availability and validate at execute | c34d298 |
| harp64 | flight64 | Longer hashed local histories with tentative updates | 335233e |
| turn64 | harp64 | Fall through a short FIFO and admit the restored prefix on correction | e03b7e9 |
| span64 | turn64 | Link adjacent shifts and Boolean operations into an unused fourth lane | f3ad0a4 |

Ribbon is an organization change, including the issue and result path.
An observed difference from Pivot cannot be assigned solely to ROB packing.
The earlier settings stay available for elapsed-time comparisons. No
selector here changes fetch width, arithmetic opcodes or retirement accounting.
A successful grant-to-grant interval excludes any provisional grant explicitly
revoked by hardware.

## State and ownership

```text
Pivot   predicted packet --> row reservation --> issue banks --> snapshots
Packed  predicted words  --> FIFO --> rotate 0..4 instruction slots
                                 --> grant --> execute --> ready prefix
                                                   |          |
                                        validated reads    binding port
                                   or precise head retry   in-order stores
```

* `head`, `tail` and `used` describe a half-open live interval. Distinct
  full and empty states share pointer equality. Capacity is a power of two.
  Up to four instructions leave the FIFO even across several predicted blocks.
  Only one taken prediction can end each input beat. The baseline bank number
  comes from slot index modulo four. The pooled prefix tree merges two halves
  in age order, then enforces the two-load limit without a second search.
* `nextMap` forwards earlier definitions within one admission group.
  Save the post-control rename map, stack and store-ticket boundary.
  The oldest valid executing correction wins. Rewind to its successor.
  Cancellation covers all in-flight multiplier stages and late reads.
  A delayed correction gates retirement, issue and the binding port by age.
  Its resolving branch cannot already be done on the resolution edge.
* A writer returns the replaced name. A nonwriter returns its own reservation.
  With 64 ROB and scheduler slots, name storage is 32 architectural plus
  64 slot reservations and 16 recycler names, or 112 names with seven-bit
  tags. Pool128 uses eight-bit tags. Free entries are overwritten only on
  retirement. Rewinding the tail recovers the reservations of the losing path.
* Default direction prediction uses 256 two-bit local histories and four
  two-bit counters per row. Harp folds the word PC with its eight-bit shift,
  uses 512 ten-bit histories and indexes 512 groups of four counters using
  the history and its three-bit shift. Tentative histories advance on accepted
  predictions and become invalid on a correction. Only retiring conditional
  branches train the committed table. Colliding simultaneous updates use
  the later lane. RAS and register checkpoints are separate.

### Turn64 admission

Before this step a short queue can supply only the previously written
instructions. Turn can append the current packet combinationally, with
a four-lane cap. All accepted fetch words still enter the FIFO array.
Its read cursor advances by exactly the number admitted into the ROB.

On a registered correction discard the old FIFO contents. Use the
surviving branch's map, stack and ticket, advance the allocation cursor
by one past the branch and subtract only the surviving live population
from capacity. Accept a prefix of the corrected packet on this edge.
Do not reserve any stores until the next clock. The first store and all
following instructions stay in the queue. An older branch resolving
during this operation can still annul the refilled slots on its own cut.
Tests vary program alignment across two 64-slot laps, replace a losing
writer, read two subsequent versions of the same destination and hold
the first corrected store under backpressure.

### Span64 selection

First arbitrate normally. A valid Boolean or shift producer selected
on lane 0 can link to its adjacent younger slot only if lane 3 is
free. The slot must still be pending, including across ring wrap,
be a legal immediate Boolean or shift operation with no second source,
and need exactly that physical result. Check both fetch status bits.
The head can never be a companion, even when the ring is full.

The two instructions retain their own destinations, completion bits
and retirement records. Lane 3 receives lane 0's result within the
execute stage. No added ALU, opcode, extra issue lane or extra credit
is available. The usual rejection and age rules apply to the complete
beat. A rejected provisional operand of the first instruction must
prevent the second result from escaping. `watchRamLink` counts actual
granted companions, including later replay and annulment. A legal
companion joins that clock's ready set only if the spare lane exists.

The tests force physical slots 63 and 0, two writes to the same register,
a producer in another lane, reserved shift bits, an unsuccessful private
probe followed by ordered success, and an access fault instead. Check
the intermediate destination at retirement and all accepted stores.
No program counter, benchmark constant or PC-dependent shortcut enters
the selection rule.

## Memory and precision

A speculative read requires explicit permission and a complete word in
the existing 4 MiB private scratchpad. No MMIO probe is allowed.
[PendingStores](../../../../rtl/SpecuNyte/rv32i/src/main/scala/scabook/riscv/RiscvSpeculative.scala)
tracks address and data separately. Older addresses must all be known.
A youngest overlapping store must cover every requested byte and have data.
Partial overlaps, denied reads and failed private responses return to the
ordered port. The original byte-window and strict alignment modes remain
distinct. Store validation can fail at acceptance even for a scratchpad
address. Posting a store before that response would lose precise exceptions.
A second binding operation waits. A failed binding transfer commits neither
the faulting instruction nor any younger operation.

Flight can select a dependent instruction one clock after a load. At execute,
the matching value must arrive from a validated read. If that consumer would
see failed data, `retry` revokes the previous execute group. Restore the pending
slots and store halves, clear provisional readiness, inhibit new grants and
honor older kills. The raw trace keeps the original attempts. The existing
`retry_previous` field identifies exactly the invalidated grants so that
`spans.py` can require one surviving grant and one retirement per test PC.
The two small test images deliberately include competing traffic.

## Reproduce

Use the repository's normal Chisel, RISCOF, Spike and Verilator environment.
From the repository root, choose one preset per gate. Do not share a build
directory between simultaneous generators.

```bash
name=flight64
bash tests/sim/check_window.sh "$name"
LSU_OUT="$PWD/rtl/DeepNyte/rv32i/target/$name/ports" bash tests/sim/issue_study/lsu/cumulative.sh "$name"
LSU_OUT="$PWD/rtl/DeepNyte/rv32i/target/$name/fixtures" bash tests/sim/issue_study/lsu/fixtures.sh "$name"
```

[PackedPrecisionSpec](../../../../rtl/DeepNyte/rv32i/src/test/scala/scabook/riscv/PackedPrecisionSpec.scala)
checks wrap, delayed control resolution, precise stores, private denial,
binding error, partial writes and predictor adaptation. Use each setting's
reported source revision to reproduce its original mapping. With the same
public ASAP7 RVT TT library and the environment in
[the timing flow](../../../../physical_design/asap7/README.md), run

```bash
bash physical_design/asap7/map.sh "$name" RiscvSpeculative "rtl/DeepNyte/rv32i/generated/$name"
bash physical_design/asap7/sta.sh "$ASAP7_OUT/$name"
```

Report both register and overall paths. The map includes flop arrays and
multiplexers, excludes external scratchpad arrays and has no physical wires
or extracted clock tree. Compare equal-work timer clocks times period.
The test platform stops on an educational trap interface. It provides no
privileged OS or multiprocessor memory model.
