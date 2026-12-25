# Completing private loads before retirement

For the cumulative branch, scheduler and two-port comparison, continue with [the combined designs](CUMULATIVE.md).

[Flow32](../../../../physical_design/asap7/MULFLOW.md) is the control for
these three opt-in DeepNyte settings. Keep one thread, four issue banks,
four four-stage multipliers, 80 integer names, a 32-slot ROB, in-order
commit and one direct data port. Use the same RV32I + Zmmul images.
The F/D experiment is independent.

| Generator setting | Admission to the early load path | What happens on a conflict |
|---|---|---|
| `mulflow` | No early read | The oldest memory operation ends its retirement group |
| `rapid` | One RR nominee, no older stores | Other loads wait for head service |
| `swift` | Also pass or forward one resolved older store | Ambiguous cases wait for head service |
| `paced` | Reserve at most one load grant per clock before RR | Losing loads remain pending and try again |

The controls are in [GenerateDeep.scala](../../../../rtl/DeepNyte/rv32i/src/main/scala/scabook/riscv/GenerateDeep.scala).
See [RiscvSpeculative.scala](../../../../rtl/SpecuNyte/rv32i/src/main/scala/scabook/riscv/RiscvSpeculative.scala)
for the queue, ownership masks and response pipeline.

## Memory contract

Enable `permitPrivate` only for an idempotent, single-writer RAM region
0x80000000 through 0x803fffff with no externally visible read effects.
Keep it low for shared memory, coherent agents, DMA or I/O in that range.
Only complete four-byte read windows inside the region can use it.
The normal valid/ready port has priority, even when held for many clocks.
The two request types share address, data, ready and error signals.

* `io.mem.valid` holds a binding request until ready. Only successful
  binding stores mutate memory. The external store occurs at commit.
* `privateRead` offers a one-cycle read with normal valid low and byte
  enables zero. The adapter can refuse it by holding ready low or
  indicating an error. A refusal wakes no destination and the load keeps
  its ordinary ordering and fault path. An accepted read irrevocably
  supplies that instruction's value if it survives to retirement. An
  older trap or redirect can still discard the speculative result.
* The private range has no external observers or writers. Reading it
  ahead of a fence cannot expose an intermediate state. Do not attach
  this optimization directly to a cache-coherent or transactional bus.
  An actual cache would also need resource reservation, response identity
  and replay across invalidations. The chapter's direct RAM responds in
  the addressed cycle. Its access time is excluded from core mapping.

The load/store queue uses each ROB slot for the access descriptor,
address, store data and completion state. A completed early load retains
both its address and a separate value. A resolved bit makes it ordinary
for retirement, so multiple such loads can retire beside an ordered store.
It never accesses RAM or releases its name a second time. A blocked load
still has its physical destination marked busy. All fallback loads take an ordered
read, even after a matching store. A device register can return data
different from the last write. A read fault must remain observable.
The legacy same-row and held-store bypass remains on the historical
RAM-only control. It is disabled in the three new settings.

## Why a missed lookup cannot silently read old data

Dispatch assigns the number of preceding stores modulo 64, counting
earlier lanes in the same packet. Retirement increments its own counter
only for accepted stores. The difference for a live load cannot exceed
32, even with wrap. Cleanup clears both counters and all speculative
ownership. A store waiting on either operand counts as unresolved.
The backing ROB entry stays live until the ordered write succeeds.

Swift and Paced cache the most recent executed store per bank. Both
address and data become valid at the EX1 boundary. With exactly one
older store, a cache entry must match the oldest live store ticket.
A miss, an overwritten entry or two or more older stores give no proof.
A perfect tag match still needs both accesses naturally aligned.
Different words are disjoint. Within one word, the store must cover
every requested byte. Shift the store data to the requested lane and
extend according to the load's signedness. A partial overlap waits.
Even a covered hit needs permission and a successful private beat.
The design spends a port opportunity to avoid assuming the load has
permission just because the store does. The same-cycle retirement of
an older store already owns the port and suppresses the early read.

## Where the cycles went

| Grant-relative clock | Flow32 | Successful private load |
|---:|---|---|
| 0 | Issue | Issue, after admission in Paced |
| 1 | Read operands | Read operands and nominate |
| 2 | EX1 | EX1, compute address and check store tickets |
| 3 | EX2 | EX2, arbitrate RAM and announce the successful return |
| 4 | WB descriptor | WB resolved value, write through registered load port |
| 5 | Snapshot | First dependent grant, snapshot |
| 6 | Earliest binding read at head | Earliest commit |
| 8 | First dependent grant on a hit at the oldest slot | |

Paced rotates among banks with ready loads in parallel with local
oldest-ready selection. An older non-load can consume the selected
bank, wasting the reservation. A lost load stays pending. Stores,
ordinary ALU operations and products need no read reservation.
An instruction only clears its own pending bit after a grant or squash.
The optimized mask checks this against the original grant rule.

## Reproduce

Run from the repository root with the usual sbt, Verilator, RISCOF,
Spike and RV32 toolchain environment. The gate regenerates the Chisel
design, runs Scala tests and lint, then verifies 40 RV32I and four
multiply programs twice against Spike, including variable waits.

```sh
for cpu in mulflow rapid swift paced; do
  bash tests/sim/check_window.sh "$cpu" || exit 1
done
tests/sim/issue_study/lsu/fixtures.sh mulflow rapid swift paced
```

The directed tests exercise register reuse, speculative squash, early
read errors, denied permission, older store failure, partial overlap,
sign extension and ordered I/O. The assembly tests compare signatures
and every PC, instruction and register write through the host store
at wait bounds 0, 6 and 19. They also run each variant with
`D7_ORDERED_ONLY=1`. The microbenchmark generator emits loop-free regions.
`target/lsu/micro.csv` under the DeepNyte project includes every observed
grant gap. A span counts both endpoints. The first gap in the pointer
chain can include older signature writes.

For Chapter 19 use the verified product-study archive, its
`products/flow/flow.csv` and a separate writable directory. Follow the
[product build and input checks](../d7mul/README.md) first.
Each `$IMAGES/<opt>/<program>/z` must contain the original `code.bin`
and `rtl.raw`. Use the original FIR ELF to locate the function
and output array. The archival DSP is separate. The source cohorts have 22
programs each including the long FIR. There is no substitution of
the short CoreMark for the separate 100-iteration experiment.

```sh
python3 tests/sim/issue_study/lsu/suite.py "$MANIFEST" "$IMAGES" "$OUT" \
  tests/sim/build/rapid_sim tests/sim/build/swift_sim tests/sim/build/paced_sim -j 3
python3 tests/sim/issue_study/lsu/fir.py "$MANIFEST" "$IMAGES" "$OUT/fir" \
  tests/sim/build/rapid_sim tests/sim/build/swift_sim tests/sim/build/paced_sim
```

The FIR checker measures from just after caller retirement through the
return, including any intervening idle clocks. It checks all 1,024 output
stores against the arithmetic expression as well as the complete trace.
Do not use the whole program time as the filter time.

The 28-byte little-endian records include effective address, store
mask and data. The observer retrieves each completed load's original
address from its own retirement bank. Never borrow the current bus
address for that purpose. The runner checks the binary digest, host
result, full trace digest, counts and widths. Whole-program counters
`ramHit`, `ramCover` and `ramDisjoint` include speculation. Only
`ramCommitted` counts successful early loads reaching architectural
retirement. `ramOlder` counts otherwise eligible nominations with at
least one older store, including those eventually served.

Map generated RTL with the same prepared RVT TT libraries and environment
as the [ASAP7 method](../../../../physical_design/asap7/README.md).

```sh
for cpu in rapid swift paced; do
  physical_design/asap7/map.sh "$cpu" RiscvSpeculative "rtl/DeepNyte/rv32i/generated/$cpu"
  physical_design/asap7/sta.sh "$ASAP7_OUT/$cpu"
done
```

This is pre-layout register timing with a separate all-path estimate.
The 1,000 ps test constraint, zero external delays, 50 ps input transitions
and 2 fF output loads are unchanged. No wire, SRAM, route or power claims.

## Revisions for the timing experiment

These settings deliberately preserve the mapped load/register-write and
product pipeline boundaries. Generated RTL and raw traces stay outside
version control.

| Revision | Change to measure |
|---|---|
| [2b10965](https://github.com/Ypologist/KryptoNyte/commit/2b10965c0c9ee52cb6e993b5ca0926ab51558bb1) | Rapid A and Swift A |
| [4791195](https://github.com/Ypologist/KryptoNyte/commit/47911954403b01ff5928026d58b04d8923b16129) | Rapid B and Swift B steer only the address and format data separately |
| [e17c9bc](https://github.com/Ypologist/KryptoNyte/commit/e17c9bccf2a5d6cb6eb8436bac2d9006aa88e0d9) | Paced A adds admission and a parallel page carry |
| [5b7bb66](https://github.com/Ypologist/KryptoNyte/commit/5b7bb667efdd60ca31cb92cccc50a01e216db85d) | Paced B removes late fanout from load admission |
| [77765fa](https://github.com/Ypologist/KryptoNyte/commit/77765fa2c66e7f3e528e6aa0cda0242ad041cd96) | Failing same-address read and fault test |
| [396d2de](https://github.com/Ypologist/KryptoNyte/commit/396d2de6901a1947e6669db73e658d3f7cbd7059) | Require successful read authorization on all three designs |

Treat A and B as historical private-RAM experiments. A same-address
store could suppress an ordered read on those revisions. Reproduce
that failure in the DeepNyte project at 77765fa with
`sbt 'testOnly *PacedPrecisionSpec'`. The corrected path requires
an actual port acknowledgment for a fallback read. This includes a
read of a device register immediately after a successful write.
