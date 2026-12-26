# DeepNyte recovery, retirement and read-port controls

These settings extend [Spark64](STRIDE64.md). The comparison keeps four issue
banks, 16 four-entry rows, 112 physical names, row turnover, one-clock short
integer dependences, four independent four-stage product pipes with bypass,
a 256-entry two-bit local history table with four counters per entry, RAS8,
early steering, two load pipelines and an eight-entry store queue. The ISA
remains RV32I with Zmmul. Select each setting by name. Keeping a selectable
experiment does not make it a performance recommendation.

## Configuration history

Each row changes only the stated options from its parent. The generator in
`rtl/DeepNyte/rv32i/src/main/scala/scabook/riscv/GenerateDeep.scala` and the
settings tests in `Rejoin64Spec.scala` encode these equalities.

| Name | Parent | Options added | First measured revision |
| --- | --- | --- | --- |
| rejoin64 | spark64 | checkpoint, stagedCut | 252b839 |
| splice64 | spark64 | splice | 9e83825 |
| weave64 | rejoin64 | splice | bf4fc06 |
| chain64 | weave64 | leadInteger | 24d274a |
| reach64 | weave64 | resumeSuffix, serviceTurn | c1c7dcc |
| bridge64 | reach64 | targetFetch | f887f8b |
| shelter64 | bridge64 | spareRead | 926372a |
| pivot64 | shelter64 | prepareTurn | 7466fd5 |

## Exact boundaries

The Chisel implementation is in
`rtl/SpecuNyte/rv32i/src/main/scala/scabook/riscv/RiscvSpeculative.scala`.
Each arrow below crosses a clock edge. The retirement snapshots are independent
of the integer and product pipelines.

```text
Spark64     resolve -> park target -> wait for older commit -> ordered cleanup
Rejoin64    age mask -> one correction at WB -> restore saved names and return history
Splice64    head and neighbor completions -> prepared head plus safe prefix -> up to 4 commits
Reach64     held terminal -> successful service, select snapshot -> suffix or next head
Pivot64     classify with snapshot -> qualify with current handshake -> same next head
```

* **Rejoin.** Keep the cut itself. The original post-row rename checkpoint
  and reverse walk restore same-row overwrites. Use the store ticket before
  the branch to truncate the queue in `PendingStores.rewind`. A concurrent
  older commitment advances the head independently. Do not reinstate an
  already released row. Preserve a surviving private read or product,
  cancel younger completions and delayed retry bits, and prevent grants
  from the old suffix on the correction edge. An older fault wins.
  Count a correction request separately from a repaired branch that
  survives to retirement. Competing or indirect misses keep ordered recovery.
* **Splice and Weave.** Use `nextPromise` to read the neighbor only behind
  a plain completed head. Stop before a control instruction, terminal,
  hole or incomplete entry. Preserve the real per-slot destination and old
  name, apply updates in order, and mask spent slots in the next snapshot.
  `popTwo` requires every live neighbor entry to be consumed. A short
  packet ending in a transfer is particularly unlikely to meet that rule.
  The Verilator view of resolved load data follows packed retirement order.
  The first reads and changes in physical state must never depend on trace
  instrumentation.
* **Chain.** A provisional integer writer cannot wake descendants on the
  normal short pulse. Check load validation and the age cut before enabling
  its deferred wake. This means a two-clock grant opportunity for that
  consumer does not guarantee two clocks all the way down a chain.
* **Reach.** A successful ordered transfer can prepare the next snapshot.
  Only `pop && request.orR` permits moving to another row. Otherwise
  `consumedTerminal` skips just the serviced stopping point. Neither case
  grants speculative dispatch credit. The interface still accepts at most
  one ordered operation. A held request is stable and an error cannot lend
  the port to a younger operation.
* **Bridge.** Reuse the asynchronous instruction read for the selected
  target at decode. `fetchBase` drives the external address, PC tags,
  direction indices and displacement arithmetic. This removes the empty
  fetch on a predicted transfer. It does not read two blocks at once.
  The memory and its address-to-data delay are outside mapped-core STA.
* **Shelter.** Two simultaneous loads still use even and odd issue groups.
  When just an even load is in register read, `readWinner` can direct it
  to the independent port. Delay `movedRead` with the beat. Both
  `fromLoad` and the retry decision use the actual response identity.
  The cumulative probes check the selected port three clocks after grant.
  No additional memory port exists.
* **Pivot.** Move the demand classification, including the cause test, into
  the existing snapshot. The actual ready, error and forwarding signals
  remain late. Check the new decision against Reach's expression every
  clock. No new architectural delay or predicted write is permitted.

## Reproduce

Use the existing [setup](STRIDE64.md) and choose a preset from the table.
For example, from the repository root run

```sh
c=pivot64
bash tests/sim/check_window.sh "$c"
LSU_OUT="$PWD/rtl/DeepNyte/rv32i/target/$c-fixtures" bash tests/sim/issue_study/lsu/fixtures.sh "$c"
LSU_OUT="$PWD/rtl/DeepNyte/rv32i/target/$c-probes" bash tests/sim/issue_study/lsu/cumulative.sh "$c"
```

The first command includes the sbt generator, Verilator lint, RTL tests, Spike
signature and retirement comparisons, and memory waits. `Rejoin64PrecisionSpec`
checks an older fault, target issue before an older delayed request completes,
and store and product rollback. `Splice64PrecisionSpec` checks jump-target
adjacency, WAW, wrapping and the precise environment call. The ordered-turn
test holds address 16 for 20 clocks, then expects three successive stores or
a precise error on the second transfer. Acknowledging the failed beat must
never retire the instruction or update memory.

For the two C filters use `fir.py --observe --adjacent` with the Chapter 19
product manifest, images, output and simulators. The flag admits shared
call/return edges and records them. It keeps the caller-exclusive and
return-inclusive clock calculation. The instruction count, every output and
the full stream are independently verified. Chapter 19's rejoin64 companion
contains the fixed GU timer, observer, per-setting measurements and physical
analysis. No benchmark binary or generated hardware belongs in this tree.
