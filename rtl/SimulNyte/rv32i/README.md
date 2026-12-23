# SimulNyte RV32I

SimulNyte takes [DeepNyte D7](../../../physical_design/asap7/DRAIN.md)
at `cf96c53c486a8f6eac3fd42c0d21c43dc986346a` and shares its four
arithmetic pipelines among one, two or four hardware contexts. A hart
can take all four lanes. Different harts can issue on the same edge.
The local register names, ROB indices and store tags never have meaning
in another context.

## Which resources are shared?

| Resource | Per hart | Total at 1 / 2 / 4 harts |
|---|---|---|
| Fetch, instruction words per cycle | Competes for a packet | 4 / 4 / 4 |
| ROB, issue and ROB-resident load/store tracking | 8 rows of 4 slots | 32 / 64 / 128 slots |
| Architectural registers | 32 including x0 | 32 / 64 / 128 |
| Physical registers | 64 including x0 | 64 / 128 / 256 |
| Bimodal predictor | 64 two-bit counters | 64 / 128 / 256 |
| EX1 and EX2 | Competes per bank | 4 / 4 / 4 pipelines |
| In-order retirement | Competes for a prefix | 4 / 4 / 4 slots |
| Ordered external data port | Competes at retirement | 1 / 1 / 1 |

Each context has its own PC, decode and rename pipeline, maps, free
list, wakeup state, four issue banks, physical file, completion array
and head logic. All eight rows are reserved for that hart. This choice
preserves the single-active-hart window even under contention. Idle
contexts cannot lend storage. The per-hart stages may drain concurrently
after a fetch stall. Global fetch, issue and retirement have independent
grants. The tradeoff is area for extra storage and control.

* The shared front end chooses a context that can consume a four-word
  packet. A losing context holds its sequential PC and injects an invalid
  packet. A previously predicted target or recovery still changes that PC.
* Each bank nominates its oldest ready operation. A rotating priority per
  lane chooses a context among the nominees. Only the winning slot leaves
  its queue. During register read the lane selects the owner's decoded
  operation and operands. Exactly four `SimulLane` modules implement EX1
  and EX2. Each context carries its own valid bits and original schedule
  tag through these two edges. Only that owner's unsquashed tag can accept
  the result. Neither a redirect nor a fault resets another context.
* Commit arbitrates between live ready prefixes. A prefix ends at its
  first memory operation, fault or redirect. An older successful store
  survives a younger fault. The faulting operation and all younger
  instructions in that context cannot retire. The trap records PC,
  synchronous cause and trap value, then the context halts. There is no
  privileged handler, CSR bank, interrupt delivery or resume operation.
* A transaction keeps its commit grant until the data port replies.
  Each arbiter rotates after service and skips unavailable contexts.
  A continuously eligible requester waits at most one turn per other
  context on that resource. A locked memory operation can delay all
  retirement. Progress assumes finite response time. Contention and timing
  are observable across harts. These are architectural isolation checks,
  without a side-channel isolation claim.

## External contract

`threads.fetchHart` and `threads.commitHart` select separate scratchpad
regions for fetch and data respectively. A physical byte is identified
by the pair (hart, RV32 byte address). The host must use both fields.
The commit tag covers every valid retirement slot. Each hart starts
at 0x80000000. Fetch is a passive, side-effect-free combinational read.
There is no fetch-valid pin. D7 ignores unused words internally, including
when no hart gets a packet. Sample only valid data requests, retirements
and issue lanes.
`threads.stopped` and `threads.traps` report independent terminal states.
`io.halted` means every enabled context has stopped. The aggregate trap
shows the lowest-numbered stopped hart. `threads.active` is a static
run mask. A host can also park a context after its final acknowledged
tohost store. Never withdraw a pending transfer. Disabled contexts are
held in synchronous reset. Ignore port activity during global reset.

Data transfers take effect once on valid and ready. An error response
must leave memory unchanged. Only committed external stores modify bytes.
D7's local nearest-store and byte-coverage checks govern forwarding.
Strict architectural runs require alignment. Chapter 19 uses a separate
4 MiB byte-window scratchpad per hart with the original benchmark access
semantics. There is no coherent shared memory, atomics, MMU, system
software or model of off-chip latency. All other [RV32I restrictions](../../SpecuNyte/rv32i/README.md)
remain. This is a bounded teaching experiment.

From this directory run `sbt 'runMain scabook.riscv.GenerateSimul 4'`.
Substitute 1 or 2 for the other configurations. Only Chisel is source.
