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
