# ReorderNyte RV32I

`RiscvOutOfOrder` demonstrates how one thread can execute past a waiting
instruction and still present an in-order architectural history. The design
dispatches one operation, selects one ready operation and commits one result
per cycle. These three operations may belong to different instructions.

This first core follows the [in-order width study](../../DuoIssueNyte/rv32i/STUDY.md).
That study saw frequent RAW dependencies and relatively few fully utilized
wide groups. Here the focus is isolating the effect of readiness and
register renaming in a small example. The control policies differ, so an IPC
difference cannot be attributed to scheduling alone.

## Four physical names

The circular four-entry reorder buffer holds decoded operations, source
values or tags, and computed results. The head and occupancy define the
live entries and their ages. An entry cannot be reused until commit.
A full buffer waits one cycle for an available entry even if the head
commits on that edge.

1. **Dispatch and rename.** Each source takes the youngest older matching
   writer's tag, an already available value or the committed register value.
   The destination receives the new slot's tag. An older consumer retains
   its original source when a younger instruction rewrites that register.
   x0 never acquires a producer. Fetch pauses at unresolved control transfers.
2. **Select and execute.** The oldest operation with both operands ready
   uses the shared integer execution logic. Successful non-load results wake
   consumers, including new arrivals. A load's address cannot wake its
   consumers. They must wait for its data. Address calculation for a younger
   store may finish early.
3. **Commit.** Only the oldest executed operation may update the architectural
   register file or access the single memory port. Backpressure holds the
   request stable. Independent younger arithmetic can keep executing. A
   synchronous fault reports the head PC, cause and trap value, discards all
   live entries and halts until reset. The environment must accept stores
   only on `valid && ready && !error`.

### Example from the delayed rob_wrap ELF

The first load targets x8. Its consumer adds five to x8. Two subsequent
independent writes target x19. The following PCs show offsets in hex from
0x80000000. The consumer's physical tag remains 1 across the wait.

| Cycle | Executes | Memory | Commits |
|---:|---|---|---|
| 6 | 10, load address | — | 0c |
| 7 | — | wait | — |
| 8 | 18, first x19 writer | wait | — |
| 9 | 1c, second x19 writer | wait | — |
| 10–12 | — | wait | — |
| 13 | — | acknowledge load | 10 |
| 14 | 14, add five | — | — |
| 15 | 20, third x19 writer | — | 14 |
| 16 | — | — | 18 |
| 17 | 24 | — | 1c |

In the simulation trace, `bypass_older` means a selected operation passed
an older **unexecuted** instruction. Merely executing while an older result
waits to commit does not increment this counter.

## Reproduce

Use the [same toolchain](../../DuoIssueNyte/rv32i/README.md) as the in-order
cores. From this directory run

```sh
sbt test 'runMain scabook.riscv.GenerateReorder'
verilator --lint-only -Igenerated --top-module RiscvOutOfOrder generated/RiscvOutOfOrder.sv
```

From the repository root run

```sh
tests/sim/check_reorder.sh
```

The gate invokes `tests/run_riscv_conformance_tests.sh --processor reordernyte`
for the full RV32I suite and compares Spike signatures and retirements.
It then reruns the architectural ELFs with memory delays and checks
`pairs`, `width_stress` and `rob_wrap` under immediate and delayed response.
The delayed run waits six cycles initially, then cycles through delays of
one to six and zero. See `target/rob_wrap.6.exec` and `target/rob_wrap.6.trace`
here for cycle and retirement views. Chisel tests also inject precise
memory and fetch faults, check register tag reuse and watch for younger
side effects.

After running the [width workload gate](../../DuoIssueNyte/rv32i/STUDY.md)
with the same environment, run this additional check from the repository root.

```sh
python3 tests/sim/issue_study/reorder.py
```

The check uses the same 22 verified images, byte-addressable memory,
cycle limits and stopping condition. All 236,802,283 retired instructions
matched the in-order stream digests and Spike counts and results. Across
307,275,807 cycles, 184,491 selections passed a waiting older operation.
The equal-image geometric mean IPC was 0.786. The machine is deliberately
small and conservative. A blocked memory request and a four-entry buffer
leave limited opportunities for reordering.

## Scope and reuse

The build uses the public Chapter 19 constants, decoder, immediate generator
and RV32I ALU from the pinned teaching sources. It reuses DuoIssueNyte's
scalar helpers, precise trap record, port and retirement interfaces and
the existing RISCOF and Verilator infrastructure. No changes to the teaching
release are needed.

The default architectural environment requires aligned halfwords and words.
A fixed byte-window input selects the direct scratchpad used for benchmark
comparisons. The scratchpad supports an unaligned transfer in one response.
No speculative branch dispatch, memory disambiguation, load bypass of older
stores, separate physical register file, privileged trap service, interrupts,
M or C instructions, caches or coherence are implemented. The tests provide
bounded RV32I evidence. No compliance certification or physical timing
claim is made.
