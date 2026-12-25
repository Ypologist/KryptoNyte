# DeepNyte with return prediction, a short integer bypass and two load ports

For 16 ROB rows with the four product lanes, RAS, short integer bypass and
two load ports, see [Pulse64 and its matched controls](CARRY64.md).

Start with [Paced](README.md). It descends from Flow32. The earlier Tag
path used a different control and scheduler. Generating `tag zmmul`
adds a product in its original execute stages. It does not select the
four-stage product lanes or the private load path. The new settings keep
those lanes, the corrected load permissions, an 80-name PRF, eight
four-slot ROB rows, four issue banks and the ten stages through completion
plus in-order commit. No default or ISA encoding changes.

## Choose the experiment

The parent is the control for **one** comparison. The bypass experiment
branches at Ptag. It rejoins the memory experiment at Pburst.

| `GenerateDeep` name | Parent | Change | Dependent ADDI grant gap | Data ports |
|---|---|---|---:|---|
| `paced` | `swift` | Rotate one load reservation before register read | 4 | 1 RW |
| `pstack` | `paced` | Predict canonical returns with an eight-entry RAS | 4 | 1 RW |
| `pahead` | `pstack` | Prepare an early correction, park fetch and validate at commit | 4 | 1 RW |
| `ptag` | `pahead` | Tag matches in parallel with scoreboard read and Relay forwarding | 2 | 1 RW |
| `plink` | `ptag` | Short fixed integer wakeup and a registered EX1 result | 1 | 1 RW |
| `pqueue` | `ptag` | Eight store slots with independent address and data validity | 2 | 1 RW |
| `ptwin` | `pqueue` | Second physical read response and PRF write path | 2 | 1 RW + 1 R |
| `pslice` | `ptwin` | EX1 circular age mask and parallel data formatting | 2 | 1 RW + 1 R |
| `pburst` | `pslice` | Add the Plink bypass without changing either load pipe | 1 | 1 RW + 1 R |
| `pfinish` | `pburst` | Form byte mask in EX1 and select captured store data in WB | 1 | 1 RW + 1 R |

Read [DeepWindow](../../../../rtl/DeepNyte/rv32i/src/main/scala/scabook/riscv/GenerateDeep.scala)
and [Window and RiscvSpeculative](../../../../rtl/SpecuNyte/rv32i/src/main/scala/scabook/riscv/RiscvSpeculative.scala).
All rows keep the existing 64-counter direction predictor and direct
jump calculation. The separate indirect-target BTB, checkpoint repair
and two-block fetch trials stay independently selectable. Ahead uses
the registered writeback correction to park a target for reuse. Commit
still decides which prefix survived. A wrong early candidate cannot
change the architectural PC.

## Which edge can use the result?

A grant at `t` reads registers at `t+1` and starts arithmetic at `t+2`.
Paced samples ordinary readiness after the producer announcement.
Ptag also compares physical tags from read and uses the writeback or
saved writeback data. Plink lets a fixed integer producer already in
read qualify a source on the current grant edge. If a consumer wins
at `t+1`, it compares tags in its own read at `t+2` and takes the
producer's registered short result in EX1 at `t+3`. The normal EX2
and WB path remains authoritative. An assertion compares both copies.
Loads and all four Zmmul instructions are excluded from that promise.
Each product keeps its own WB reservation and long wakeup.

A one-clock recurrence describes dependent **grants**. The instruction
still traverses the whole pipeline. Contrast Nanhu's documented
[pre-issue operand capture](https://docs.xiangshan.cc/projects/design/zh-cn/nanhu/backend/issue/)
with the post-grant read here. The published
[operation latencies](https://docs.xiangshan.cc/zh-cn/dev/integration/overview/)
alone cannot establish grant spacing in a benchmark.

## Ordering and resource limits

`PendingStores` reserves tickets at dispatch. A packet waits if its
stores would exceed capacity. Tickets wrap modulo 64. A load carries
the number of stores dispatched before it, which bounds its search
between the oldest unretired ticket and its own exclusive endpoint.
An otherwise idle bank may send a store's ready half once. The other
half becoming available permits ordinary final execution. Re-reading
a captured half must give the same bits. The fragment leaves the ROB
entry pending and cannot produce a completion, trap or external write.
The ROB continues to track each load until commit. No post-commit
write buffer is assumed.

* Check every older address. An unknown or unaligned older store
  requires ordered service. A known disjoint store can lack data.
* Among overlapping stores, pick the **youngest older** one. Require
  ready data and full byte coverage, including the correct lane offset.
  A younger byte overriding an older word vetoes a word bypass. There
  is no speculative merge of partial records with RAM.
* A forwarded read also requires permission and a successful private
  response. A denial, error, unresolved overlap or port conflict sends
  the instruction to ordered head service. Only that binding operation
  may raise an access fault. A device always takes the ordered path.
  Cleanup kills unresolved names, tickets, partial stores and younger
  register writes. A successful older store remains visible.
* Pslice registers the mask of older tickets in EX1. A just-retired
  head drops out via the current valid mask. Dispatch cannot reuse
  a still-valid slot on the release edge. An assertion compares this
  result against the ordinary distance calculation. Pfinish snapshots
  the winning one-hot mask and formatted candidates on the same edge
  as the private RAM word. WB selects saved data even if the slot is
  reused. Neither change advances the permission check.

### Platform contract

The private region is a side-effect-free 4 MiB RAM at `0x80000000`.
Set `permitPrivate` only for a single writer and no DMA or concurrent
observer. `D7_ORDERED_ONLY=1` disables both early paths in the driver.
Both ports support any in-range word, including the same word. The
driver supplies the pre-edge bytes. A concurrent older store must pass
the same disambiguation test. The harness uses aligned ISA accesses
and a separate byte-window convention for the historical binary images.

| Port | Request | Response | When blocked |
|---|---|---|---|
| 0 ordered | `io.mem.valid`, address, mask, data | `ready/error/rdata` | Hold the binding request until accepted |
| 0 private | `privateRead` with `io.mem.valid` low and zero mask | Same response pins | Discard the offer and retry in order |
| 1 private | `load2.valid/addr`, read-only | Independent `load2.ready/error/data` | Discard the offer and retry in order |

Banks 0/2 share a rotating reservation for port 0. Banks 1/3 share
another for port 1. A losing load stays pending. A granted load can
later lose port 0 to a binding request. Port 1 can succeed during that
stall. This contract needs two **real reads** or an equivalent memory
system with explicit conflict handling. A single-read array plus two
request slots cannot supply these results. A store uses port 0, so the
peak mix is two reads or a read and a store. Cell mapping covers the
core, extra PRF path, selectors and queue. It excludes RAM macros,
wire delay, clock distribution, and external response timing.

## Reproduce

Use the same [toolchain and environment](README.md) as Paced. From
the repository root, with Spike and the bare-metal compiler on PATH,
run the public gates. Each setting elaborates via sbt and exercises
Verilator, 40 RV32I and four multiply ELFs against Spike, a second pass
with waits, the directed Scala tests, lint and speculative ELF cases.

```sh
for c in pstack pahead ptag plink pqueue ptwin pslice pburst pfinish
do
  bash tests/sim/check_window.sh "$c" || exit 1
done
L=tests/sim/issue_study/lsu
bash "$L/fixtures.sh" ptag plink pqueue ptwin pslice pburst pfinish
bash "$L/cumulative.sh" pstack pahead ptag plink pqueue ptwin pslice pburst pfinish
```

`cumulative.S` has 128 dependent adds, two 128-load regions (word
address parity held constant or striped), and a same-issue-group test
with filler instructions. Each grant is paired with its retirement PC.
At zero wait, the dual-load checker also tests the two actual success
bits at grant plus three clocks. Wait cases require at least one
successful secondary response while the ordered port is stalled.
`PrivateChecks` forces a secondary-only refusal and error, including
an ordered fault that preserves the older load and prevents a younger
store. `PendingStoresSpec` drives a wrap through tickets 62, 63, 0, 1
and tests address-first, data-first, partial overlap and cleanup.

In `--execution`, `primary` and `secondary` are five-bit status words.
Bits 4 through 0 mean eligible, older stores at launch, proved
disjoint, proved covering and successful private read. Inspect the
qualifier before counting a bit. `ordered_store` marks a completed
binding store. `address_parts` and `data_parts` count fragments in
register read, one clock after issue, on dual-read models. A fragment
uses an issue opportunity and can still be squashed.

The legacy `fetchEdges` counter excludes ROB, PRF and redirect blocks.
It cannot observe an independent dispatch hold for a full store queue.
Treat it as a capacity count. Use actual grants and retirements to
measure progress. `robFull` counts blocked dispatch, while `occupiedRows`
sums resident rows over clocks. A retiring row can allow a new packet
even at full occupancy. Store fragments count as grants.

Run [suite.py](suite.py) as for Paced. The optional `--compare ROOT`
streams every retirement byte against `ROOT/<opt>/<name>/rtl.raw`
and also checks the independent manifest hash, signature, record length
and count. Use `fir.py --observe` with the same arguments as `fir.py`
to partition eligible private attempts during the 1,024-output kernel.
The raw execution trace must come from this driver. Kernel events include
speculative work on those clocks. Do not infer the number of committed
loads from those events. The 100-iteration CoreMark timer is separate
from the short batch input.
