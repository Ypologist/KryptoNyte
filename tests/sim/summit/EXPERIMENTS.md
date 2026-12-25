# Replaying SummitNyte checks

Start with the [build and configuration table](../../../rtl/SummitNyte/rv64gc/README.md).
Tests take paths to local ELF images and external reference tools. Use a
fresh scratch directory per test. No downloaded tests or benchmark sources
are part of this change. The test harnesses validate different properties.

## Signature and retirement gates

The [base verification instructions](https://github.com/Ypologist/KryptoNyte/tree/cbaa4b78ea8755d3b45014d5e6630780af0a1cad/tests/sim/summit)
explain how to produce a reference tree. Use V0 for that directory, REF
for the directory containing its summary.tsv, V for this tests/sim/summit
directory and OUT for absolute local scratch space.

```sh
bash "$V/build-protected.sh" protected
python3 "$V0/sweep.py" "$PROTECTED" "$REF" "$OUT/protected" --limit 25000000
for tree in "$REF"/rv*i_m_*; do
    test "$(basename "$tree")" != rv64i_m_vm_sv39 || continue
    python3 "$V0/sweep.py" "$SIX" "$tree" "$OUT/six/$(basename "$tree")" --limit 25000000 -j 2 || exit 1
done
```

PROTECTED is the protected VSummitHart. SIX is the direct six-pipe
VSummitSystem. The full protected gate checks 1,272 inputs at two schedules.
The corresponding non-PMP selection is 1,236. Thirty-six historical Sv39
tests install physical protection regions. Direct speculative ports have
no PMP and do not qualify for that gate. Test the separate Sv39 directed
stream as well. Wait bounds 0 and 5 vary blocked responses. The direct
simulation's RAM model stops comparisons at the first completion store.

The [Sail reference model](https://github.com/riscv/sail-riscv/releases/tag/0.17.1)
can independently compute the same historical signatures. Provide ACT4 at
[the framework revision](https://github.com/riscv/riscv-arch-test/tree/b3545c0d15465df79976cdaab1878cdd28ac10a4).
Only its config/sail example is needed for this cross-check.

```sh
python3 "$V/sail.py" "$ACT4" "$OUT/sail" "$REF" -j 2
```

The upstream maximal profile enables features outside the machine.
The script restricts instruction support, disables vector execution,
configures 16 PMP regions, Sv39 and Bare, 256 MiB RAM, high-priority
alignment traps and writable delegation masks. It validates the result
before executing each original ELF and comparing every signature byte.
The exported ISA string may still enumerate vector-length descriptors.
The V support level is Disabled. Some platform and CSR choices remain
model defaults. These inputs neither run ACT4 discovery nor measure
normative rule coverage. That requires a matching UDB profile, DUT linker,
interrupt and console macros, self-checking images and a coverage run.

The event comparator uses privilege, PC, original bits, destination and
data through the successful HTIF store. It does not independently match
every CSR, flag and RAM beat. Tests also check fflags, live guard words,
trap causes and saved PCs from software. We did not add a mandatory
[XiangShan Difftest](https://github.com/OpenXiangShan/difftest) dependency.
A future adapter would need ordered multi-retire packets, trap events,
memory data and explicit handling of nondeterministic timer reads.
[Olympia](https://github.com/riscv-software-src/riscv-perf-model) could explore
trace assumptions. It cannot validate the discarded instruction stream.

## Two-hart checks

Use the [pinned litmus-tests-riscv repository](https://github.com/litmus-tests/litmus-tests-riscv/tree/08728edcd99c7e1819d2d4c6789df6d5299ccb69).
The local compiler consumes the 36 BASIC_2_THREAD files, retaining their
register initialization and ordered bodies. The collection code fences
only after the tested operations. The final register or memory pair must
appear in the accompanying model-results/herd.logs. No herd installation
is needed to compare against that published set.

```sh
python3 "$V/litmus.py" "$LITMUS" "$OUT/litmus" "$PROTECTED" "$SPATIAL" "$TWIN"
python3 "$V0/smp.py" --out "$OUT/order" --sim "$PROTECTED"
for elf in "$OUT"/order/*.elf; do
    for wait in 0 5; do
        "$TWIN" --elf "$elf" --latency 4 --wait "$wait" --cycles 60000 || exit 1
    done
done
```

SPATIAL and TWIN are the two VSpatial executables. In the published-state
check, 36 tests times four schedules times three RTL presets produced 432
permitted observations. There were 70 distinct RTL test/outcome pairs
against 130 possible pairs in the logs. Spike adds one observation per
test. No thread schedule here is exhaustive. The separate four programs
exercise fenced message passing, store buffering, release/acquire AMOs
and interference with a reservation.

The equal-work probe in share.py counts 16,384 products for each machine.
It checks a total of 2,932,165,222,400 with private slice answers, includes
cache initialization and verifies the actual number of retired MULs.
The trace interval excludes the final handshake. With two harts and a
backing beat of eight clocks, wait bound zero, the two intervals were
66,592 and 66,590 clocks. The overall completion clock was 70,765,
compared with 79,950 for one eight-wide context. Mixed issue, memory-bank
contention and full utilization are different counters.

## Directed failure cases

* In faults.py the denied data doubleword lies in a hole in Spike's memory.
  A failed transfer reports no retirement, then the precise data port
  retries it. With zero waits, an older store commits at clock 34 and
  cause 7 occurs at clock 37. A failed load at 85 gives cause 5 at 88.
  Four runs each match 58 retired events.
* In targets.py FENCE.I restarts at a jump whose target is byte 30 of a
  32-byte response. A missing upper halfword forces a fresh fetch. The
  zero-wait, 2,589-retirement program costs 808 clocks on Flight and 552
  with the local second prediction enabled. This is a deliberately dense
  control-transfer test. Speculative counters include polling.
* The original cold bank experiment could sustain all four loads and
  two stores for only seven consecutive clocks. A repeated, warmed body
  sustained 256. Same-bank strides and long write-through transactions
  still serialize the stream.
* In twin.py three floating-point requests from each context can enter
  together. A deliberate invalid operation sets only the second hart's
  exception flag. The spatial trace records the five flags on retirement.

## Change read bandwidth independently of miss capacity

Use the cache hierarchy executable as the control. These alternatives
preserve the total L1D and L2 data capacities. All keep a single bank
update and one write-through slot. Extra reads cannot allocate a miss,
accept a store, pass an unresolved older store or read through a pending
write to that sector. The original path handles covered forwarding.
Only the primary arbiter can claim the refill queue. A rejected load
can retry there. Keep retirement permission distinct from a cache hit.

```sh
p=rtl/SummitNyte/rv64gc
v=tests/sim/summit
out="$p/build/memory"
for cfg in hierarchy read-pair four-banks one-record read-pair-twin; do
  bash "$v/build-spatial.sh" "$cfg" || exit 1
done
python3 "$v/ports.py" "$out" "$p/build/hierarchy/VSpatial" "$p/build/read-pair/VSpatial" \
  --four "$p/build/four-banks/VSpatial" --one "$p/build/one-record/VSpatial"
python3 "$v/pair.py" "$p/build/read-pair-twin/VSpatial" "$out/pair"
python3 "$v/litmus.py" "$LITMUS" "$out/concurrency" "$p/build/read-pair-twin/VSpatial"
```

The simulator tracks the bank, address, size and data from store
retirement to backing acceptance. Simultaneous drain and replacement
are legal. Check 779 accepted loads and 388 stores including three
partial stores and the final mailbox write. The test reports the
number of consecutive clocks with four retired loads and two stores
from inside its unrolled body. All 24 cases have 1,667 retirements
per case and match Spike. A separate two-hart test repeats all 36
upstream basic litmus bodies at four wait settings.

| Preset | Banks | L1D lookup ports per bank | Shared records per bank |
|---|---:|---:|---:|
| hierarchy | 8 | 1 | 2 |
| read-pair | 8 | 2 | 2 |
| four-banks | 4 | 1 | 4 |
| one-record | 8 | 1 | 1 |
| read-pair-twin | 8 | 2 | 2 |

At stride 64 and one clock per beat the extra port cut 4,825
clocks to 4,469. It served 382 secondary hits and supported a
64-clock streak. At eight clocks per beat the same 382 hits saved
zero clocks. Both runs took 5,843 clocks. The one-record preset
matched all six control durations. The test needs no second
outstanding fill in one bank. The record budget is the lesser of
the L1 and L2 limits, divided evenly over banks. Each miss has
one shared record throughout both levels.

Four banks double the number of sets per bank at constant capacity.
Initialization takes 8,192 instead of 4,096 clocks, so the extra
4,096 startup clocks are not evidence of a run-time bank bottleneck.
Compare the two strides on each machine and inspect the transfer
streaks. The secondary lookup represents an extra read of every
way, with additional selection and wiring costs. No clock or area
has been assigned to these cache-equipped machines.

### Split the local double-transfer scan

`Front.scala` originally scans the response, decodes slot zero, chooses
a second offset, expands the remaining compressed instructions and updates
the request PC on one edge. `Stages.predictionEntries` defaults to zero.
For `split`, stage A registers the response, PC and first prediction.
It guesses the successor from 64 direct-mapped, fully tagged PC entries,
falling back to PC + 32. Stage B finishes the scan and compares the
next PC of the accepted packet with the guess. On a mismatch it drops
the tentative successor and retries at the decoded PC. A restart kills
the pending beat. A stalled output holds the beat. An unsupported
instruction still stops packet formation for precise execution.

The table predicts the end of a predicted packet. It does not override
branch execution or replace the committed recovery map. Count `checked`
accepted, non-pausing packets, `discard` address mismatches, `learned`
lookups with a prior tag hit, and `stale` mismatches among those hits.
These counters overlap. The paired-transfer count can include a
speculative packet that is later squashed.

```sh
p=rtl/SummitNyte/rv64gc
v=tests/sim/summit
out="$p/build/probes"
for cfg in flight paired split; do bash "$v/build-wide.sh" "$cfg"; done
python3 "$v/targets.py" "$out/second" "$p/build/flight/VSummitSystem" "$p/build/split/VSummitSystem"
python3 "$v/lookahead.py" "$out/look" "$p/build/paired/VSummitSystem" "$p/build/split/VSummitSystem"
```

`next-packet.S` changes a jump from PC + 64 to PC + 192 and executes
FENCE.I. The linked jump executes eight times each way. Spike and both
implementations agree on all 149 retirements at 0, 1, 5 and 11 waits.
Split saw four mismatched hits in each run. No guard store retired.
The separate 2,589-instruction local-target stress took 808, 552 and
811 clocks for Flight, Paired and Split at zero wait. At five waits it
took 4,697, 3,161 and 3,161. A lookup miss can waste the extra edge even
when the paired scan is useful. These counts say nothing about the
cost of a clock or the frequency of such transfers in other programs.

### Observe flags on the same edge

Use an absolute path to a separate output directory for each run. Keep
Python assertions enabled. `flag_group.py` accepts one or more
single-context direct-memory six-pipe simulators. `rates.py` takes one.

```sh
p=rtl/SummitNyte/rv64gc
v=tests/sim/summit
for x in six flight paired guarded split; do bash "$v/build-wide.sh" "$x"; done
python3 "$v/flag_group.py" "$out/flags" "$p"/build/{six,flight,paired,guarded,split}/VSummitSystem
for x in flight split; do
    python3 "$v/rates.py" "$out/$x" "$p/build/$x/VSummitSystem"
done
```

A scalar FP instruction reports five flags. At retirement they contribute
to one sticky register. Avoid relying on a single flag from the last
writer. In this Flight trace the first six operations and two integer
instructions all retire on clock 96. The following CSR read is serialized.

| Destination | Double-precision case | Flags in hex |
|---|---|---:|
| f16 | Maximum finite times two | 05 |
| f17 | Least subnormal times one half | 03 |
| f18 | Zero times infinity plus one | 10 |
| f19 | Signaling NaN | 10 |
| f20 | One half times two | 00 |
| f21 | One plus the least subnormal | 01 |

The old divide-by-zero flag (08) survives, giving 1f. Clear the flags
and change the order of the contributions for single precision. The
second read must give 17 in hex. Finally clear and read zero. Each
of the five designs at waits 0, 1, 5 and 11 passed all 54 retirements.
The harness checks the flags per trace entry, the same-cycle grouping,
the readback after that cycle and architectural results against Spike.
This complements the older wrong-path and fault checks in `fma.S`.

### Time a result, a resource and its caller separately

For each arithmetic operation the first body contains 64 independent
groups. Each group fills the target resources. Independent integer
instructions occupy any remaining slots. The serialized divide and
square-root bodies use single operations without padding. The second
body contains 64 RAW-dependent operations. Each `rates.csv` records
all 63 spacings in each body as count x interval. The steady rate is
63 times the group width divided by the elapsed clocks between the
first operation of the first and last group. The inclusive trace span
is also recorded. These are retirement observations for the chosen
inputs. The histogram is not a universal instruction latency table.

| Operations | Operations per group | Independent spacing, Flight | RAW spacing, Flight |
|---|---:|---:|---:|
| ADD | 8 | 1 | 1 |
| MUL, MULH, MULHSU, MULHU, MULW | 2 | 1 | 5 |
| DIV, DIVU, REM, REMU | 2 | 65 | 65 |
| DIVW, DIVUW, REMW, REMUW | 2 | 33 | 33 |
| FADD, FSUB, FMUL, FMADD, FMSUB, FNMADD, FNMSUB in S and D | 6 | 1 | 8 |
| FDIV.S and FSQRT.S | 1 | 34 | 34 |
| FDIV.D and FSQRT.D | 1 | 63 | 63 |

The two 32-image runs each matched 17,288 retirements. All 64 groups
per operation retired with their target operations together. Split
adds one clock to each spacing of the last four serialized operations
(35 or 64). It must re-enter the window through the additional fetch
stage. None of the other 28 operations changed spacing. This result
isolates overhead around an arithmetic unit whose implementation
did not change. Consult the [unit timing experiments](../../../physical_design/summitnyte)
for the separate standalone circuit boundaries.
