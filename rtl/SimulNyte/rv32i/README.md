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

## Reproduce the RV32I checks

From the repository root use the [DuoIssueNyte tools](../../DuoIssueNyte/rv32i/README.md)
with OpenSSL development headers and libcrypto for the SHA-256 records.
The hardware project uses sbt, Scala 2.13 and Chisel 7. The scripts below
use Bash and Python 3.10+ on Linux. The tested harness used Verilator 5.032,
GCC with C++17, Spike and RISCOF.

~~~bash
tests/sim/check_simul.sh
~~~

1. Run `check_window.sh drain` on the unchanged D7 configuration. This
   builds the strict-alignment ELFs and independent Spike references.
   Use `--reuse-drain` only with those current artifacts.
2. Elaborate, lint and compile the three SimulNyte machines. Require
   exactly four shared lane instances in each. With only hart 0 active
   on every machine, compare the complete per-cycle retirement files
   with D7. Exercise 40 architectural cases at both wait settings. The
   two fence cases load the same bytes.
3. Run [IsolationSpec](src/test/scala/scabook/riscv/IsolationSpec.scala).
   Interrupt live work with reset, hold a store then return an error,
   inject an independent fetch fault, redirect over a store and reload
   private words with distinct values at the same local address.
4. Rotate the starting ELF so each hart on each concurrent machine
   executes every case, with distinct programs in a batch. Check
   signatures, retirement order and memory records through the terminal
   store against each program's Spike log. For a delayed run the first
   transfer waits six cycles. After transfer i the next waits i modulo
   seven cycles. The held tag, address, mask and store value must remain
   stable. Each hart has a retirement watchdog.
5. Replay `speculation`, `pairs`, `rob_wrap` and `width_stress`
   with the same checks. Event logs must show contested lanes and at
   least two harts winning on the same clock in the first concurrent
   batch at each latency. In each `events` file four comma-separated
   issue fields show hart:PC in bank order. A dash means no issue.
   A commit owner without a retirement or a request has no significance.

Evidence goes to a fresh `target/check.*` directory printed by the
script. It contains 240 solo, 480 concurrent and 24 directed hart-runs.
These are bounded tests of unprivileged RV32I, without any certification
or universal fairness claim.

## Run the throughput experiment

Reuse the [22-image study](../../DuoIssueNyte/rv32i/STUDY.md#reproduce-the-study)
through `measure.py` and the D7 reference. Use identical images and the
same `BOOK` environment variable. The DSP image uses RV32I software
multiplication. The experiment excludes Zmmul and cache replay.

~~~bash
# After check_simul.sh and the in-order image/retirement study
python3 tests/sim/issue_study/window.py drain
python3 tests/sim/issue_study/simul.py "$scratch/results" --jobs 4
python3 tests/sim/issue_study/simul.py "$scratch/results" --verify-only
~~~

Set `scratch` to an external working directory. Use `--resume` to finish
an interrupted study with the same images and simulator binaries. Use
`--mix compute` to run just one mixed cohort. `--jobs` controls host
parallelism. Every launch uses one Verilated core and one clock.
Simulate one, two and four copies of each image. For a four-copy comparison
repeat the identical deterministic batch time four, two or one times,
respectively. Also execute four ordered lists of four different programs.
For each list launch consecutive groups of one, two or four, waiting for
the last member of each batch before starting the next. A hart parks on
its own terminal store. Count from cycle one after reset through this
handshake. Every job must match D7's output, retired instruction count
and SHA-256 of the full 28-byte architectural records. The one-hart
machine must also match D7's cycles and selected event counts.

## Read one isolation trace

Run `sbt test` in this project. The trace starts at one after the
in-flight reset. Issue masks are decimal, one per hart, with bank 0 in
the low bit. The integer after a retiring hart is its local word index
from 0x80000000. Redirect and stopped are hart masks.

| Cycle | Issue masks h0,h1,h2,h3 | Retirement | Observation |
|---:|---|---|---|
| 13 | 0,0,15,0 | h0 word 0 | Older addi writes x1 = 11 |
| 14 | 0,0,0,15 | h1 words 0,1 | Taken branch skips word 2 |
| 15 | 15,0,0,0 | h2 word 0 | Only h1 redirects |
| 16 | 8,0,2,0 | h3 word 0 | h0 uses lane 3, h2 uses lane 1 |
| 17 | 2,0,13,0 | none | h0 uses lane 1, h2 uses 0, 2 and 3. The data port waits |
| 18–23 | varies | none | h3 stopped after a fetch error. h0 still owns the stalled port |
| 24 | 0,15,0,0 | none | h0 store returns an error, cause 7, PC 0x80000004 |
| 25 | 0,0,15,0 | h2 word 1 | h2 stores 33 at its local address zero |
| 27 | 0,15,0,0 | h2 word 2 | h2 reads 33 while h0 and h3 are stopped |
| 30, 32 | 0,15,0,0 | h1 words 3, 4 respectively | h1 stores and reloads 22 in its own region |

An issue grant is speculative. Faulted or squashed work can occupy a
lane. The trace shows h0's older instruction surviving and h0's store
and all its successors absent from architectural retirement. The test
checks trap metadata, bus ownership, ordered writes and continuing
retirement after a neighbor stops. It also checks that a persistent
request never loses four service turns in this trace.

See the [last-hart commit comparison](../../../physical_design/asap7/SOLO.md)
for the selectable settings, directed streams and measured timing tradeoffs.
