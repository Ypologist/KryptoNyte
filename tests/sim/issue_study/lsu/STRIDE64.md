# DeepNyte load reservations and direction history

These are selectable four-wide RV32I + Zmmul experiments on [Pulse64](CARRY64.md).
Keep `pulse64` for the original FIR and GU measurements. No preset adds an
instruction, decodes a benchmark PC or treats a load as architecturally
successful before its response.

## Feature manifest

Every row retains 16 four-slot ROB and issue rows, 112 physical names,
streaming commit and row turnover, four independently pipelined M4 lanes,
five-cycle product recurrence, the one-cycle short-ALU path, RAS8, validated
early target parking, two private read paths and the eight-entry store queue
with separate address and data collection. The scheduler has four banks.
A row holds at most four operations and ends at the first predicted taken
transfer. A partially occupied row uses a whole row position. The four-lane
design still retires, trains history and authorizes external writes in order.

| Preset | Parent | Increment in DeepWindow | Direction | First prospective load consumer |
|---|---|---|---|---|
| pulse64 | carry64 | holdPulse | 64 counters | sampled, G+5 |
| stride64 | pulse64 | responseWake | 64 | confirmed WB, G+4 |
| jet64 | pulse64 | predictLoad | 64 | load or B-type branch, G+2 |
| prism64 | pulse64 | localDirection | 256 × 4 | sampled, G+5 |
| sprint64 | jet64 | leadInteger | 64 | also short integer writers, G+2 |
| trim64 | jet64 | splitPermission | 64 | load or branch, G+2 |
| glide64 | trim64 | resumeSuffix | 64 | load or branch, G+2 |
| crest64 | trim64 | localDirection | 256 × 4 | load or branch, G+2 |
| spark64 | crest64 | warmDirection, registerPreview | 256 × 4 | load or branch, G+2 |

G is the **producer grant**. These best-case intervals require a resident
consumer, available bank and writeback slot, and a successful private beat.
The ordinary ALU grant interval remains one clock. Provisional integer
writers on Sprint64 must wait for validation before announcing their result.

## Read the implementation

* [GenerateDeep.scala](../../../../rtl/DeepNyte/rv32i/src/main/scala/scabook/riscv/GenerateDeep.scala)
  composes the presets. See the matching settings checks in
  [Stride64Spec.scala](../../../../rtl/DeepNyte/rv32i/src/test/scala/scabook/riscv/Stride64Spec.scala).
* [RiscvSpeculative.scala](../../../../rtl/SpecuNyte/rv32i/src/main/scala/scabook/riscv/RiscvSpeculative.scala)
  carries the physical name through `sourceMask`, `previewTags` and
  `previewRR`. `privateBeat` supplies tag-matched data or denies the
  speculative read. The original in-order transaction remains available.
  The primary port is shared with ordered accesses. The second port is
  read-only. Each port accepts at most one load from its parity group.

```text
edge             G          G+1       G+2        G+3           G+4
load             select     RR        address    permissions   WB data
dependent                              reserve    RR + check    EX1 bypass
denied                                           veto          no EX1
```

An unanswered, ordered, unsafe, misaligned or faulting access cannot release
a tentative consumer. The consuming row remains live, loses its execution
valid bit and is returned to pending unless flushed. Cleanup takes priority.
Jet64 requeues immediately. Trim64 and Sprint64 register the veto. A partial
store cannot speculate on an unconfirmed data word. Neither a multiplier
nor a store uses provisional wakeup. Sprint64 suppresses tentative ALU
broadcasts and emits a validated EX1 tag instead. This avoids a chain of
unvalidated promises. A direction change still takes effect precisely at
the retirement boundary.

Trim64 moves store-byte mask construction to address collection. The
lookup still checks age, validity, known address, byte overlap and data.
It also registers the successful response identity, bypasses that name
into the scoreboard sample and clears the busy bit separately. Spark64
predecodes the tag at the existing RR register and checks equality with
the original EX1 expression on every edge.

Glide64 omits an acknowledged terminal from the *next* snapshot's stopping
mask only for a nonempty suffix of the same row. An outstanding request,
access fault, pop or lookahead cannot authorize that shortcut. No younger
store is accepted on the same edge.

Prism64 indexes 256 local histories by PC bits 9 through 2. Each history
selects one of four saturating two-bit counters. Training updates the
old history's counter and then shifts in the actual direction. Only an
accepted branch trains. Spark64 resets odd histories weakly taken and even
histories weakly not taken. Reset history zero still predicts fall-through.
This is a cold-start rule. There is no preloading of program information.

## Verification

Follow the existing project setup for sbt, Verilator, the bare-metal GNU
tools, Spike and RISCOF. From the KryptoNyte root, select one preset or
repeat the three commands for each row.

```sh
c=spark64
bash tests/sim/check_window.sh "$c"
bash tests/sim/issue_study/lsu/fixtures.sh "$c"
bash tests/sim/issue_study/lsu/cumulative.sh "$c"
```

On predictive-load presets the first command includes
[retry.sh](retry.sh). It compares all retirement records and a seven-word
signature to Spike for two interleaved chains at waits 0, 6 and 19 with
both the private and ordered-only contracts. The trace's
`retry_previous` bit for bank i cancels exactly that bank's prior
reservation. A veto can never subtract an unpaired grant. The tests
require exactly one surviving grant and one retirement per chain PC.
The final odd-bank chain link may compete with unrelated younger loads.
The test checks simultaneous launch, five uncontested two-clock edges
and a lower bound for the contested edge. The directed Scala test
independently denies private reads and checks every early integer
reservation against the next-cycle veto before accepting the original
ordered grant sequence.

Use the separate Chapter 19 GU study for exact image and trace checksums,
timer boundaries, crosschecks and mapped timing. These tests cover the
specified educational direct-memory interface. They do not test a coherent
cache hierarchy, external memory latency in STA or privileged software.
