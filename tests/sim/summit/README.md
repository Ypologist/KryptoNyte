# SummitNyte RV64GC verification

[Cairn10](CAIRN.md) lets the earliest retiring direction error use the tagged
training port. Check how the new policy changes later prediction and grouping.

[Fjord10](FJORD.md) routes scalar floating-point loads and stores through the
shared window. Compare simultaneous transfers with repeated offers.

[Harbor10](HARBOR.md) shares two complex integer starts. Compare product
rates, class budgets and completed transfers on the same machine.

[Census](CENSUS.md) measures grants and concurrent transfers for one or two
harts. Compare offered requests with accepted reads and writes.

[Cove10](COVE.md) compares two and six positions for standard vector AES
rounds within the same shared arithmetic pool.

[Delta10](DELTA.md) adds binary16 to the six shared arithmetic paths. Check
scalar and packed result bits, flags, rates and restart.

[Horizon10 fallback](BYPASS.md) uses live selection when the route queue is
empty. Compare the repairs and delays with the mandatory queue.

[Horizon10](HORIZON.md) compares a mandatory ahead descriptor with live block
selection. Count repairs and empty-queue delays separately.

[Rapids10](RAPIDS.md) separates the interval between dependent products from
the number of independent starts. Check both launch budgets, the divider and
the matched cold guests.

[Basin10](BASIN.md) uses a 160-entry ring and independent admission credits to
test window, branch and load/store pressure.

[Estuary10](ESTUARY.md) lets a multiply launch before a late addend is ready
in the shared scalar and vector units.

[Inlet10](INLET.md) shares arithmetic slots with 128-bit groups and tests
element restart on a load or store fault.

[Shoal10](SHOAL.md) reserves future result slots for shared scalar arithmetic
and checks wrong-path exception flags.

[Atlas10](ATLAS.md) checks wide translation, page permissions and the
retirement boundary of a timer interrupt.

[Brook10](BROOK.md) compares stride and indexed prefetch hints. The
[serial graph lab](workloads/gapbs/README.md) verifies two sizes and separates
traversal clocks from whole-guest activity.

[Tide10](TIDE.md) validates early loads across unresolved stores and tests
late fault, squash and cross-hart replay behavior.

[Weave10](WEAVE.md) explores one issue decision for two adjacent shifts,
including precise interrupts and separate issue and retirement counts.

This is an independent educational RISC-V implementation. It uses the
KryptoNyte layout and standard RV64GC encodings. The serialized hart is the
architectural and operating system control. It executes one instruction at
a time, including its data access. Speculative bandwidth, cache and protected
memory configurations have separate gates in the stacked changes.

[Terrace48](SV48.md) adds optional four-level address translation to the
precise hart and four-port walker. The default remains Sv39.

See [Terrace](TERRACE.md) for the full-line hierarchy, four-walker test,
fixed GU100 controls and Linux user-mode interval.

[Confluence](CONFLUENCE.md) shares eight execution slots dynamically
between two hardware threads and retains Crest Twin as a fixed-split control.

[Fold8](FOLD.md) tests ready-source copies and integer constants
at rename, including recovery after speculative work.

[Grove8](GROVE.md) compares the original local predictor, tagged geometric
histories and a statistical corrector on the same eight-slot machine.


[Reach8 and Reach10](REACH.md) share a 48-entry raw instruction queue
and test intake, decoder and retirement widths separately.

## Build from the repository root

```sh
v=tests/sim/summit
p=rtl/SummitNyte/rv64gc
out="$p/build/results"
bash "$v/build.sh"
sim="$p/build/hart/VSummitHart"
python3 "$v/regression.py" --sim "$sim" --out "$out/directed"
python3 "$v/smp.py" --sim "$sim" --out "$out/smp"
```

The build fetches the pinned BSD-licensed [Berkeley HardFloat](https://github.com/ucb-bar/berkeley-hardfloat/tree/269c45fb57d39e6f9ffa9470b649a4cab978736e)
Chisel dependency into ignored build space. Set `HARD_FLOAT` to a clean
checkout at the same commit for offline use. The JVM entry point is
`sbt 'runMain scabook.riscv.GenerateSummit hart'` in the project directory.
Generated SystemVerilog is disposable. Tested with sbt 1.12.9, Scala
2.13.18, Chisel 7.15.0, JDK 25, firtool 1.158, Verilator 5.032, a C++17
compiler, Clang and LLD 21.1.8, GNU bare RISC-V GCC 15.1 and Spike
1.1.1-dev. The shell recipes use Linux and Python 3.11 or newer.

The directed RV64 image checks architectural state, arithmetic and
compressed control transfers. The Sv39 image uses Spike's Svadu option
to match hardware PTE updates, a delegated store fault, return and a
nonleaf global mapping. Compare PC, privilege, encoding, integer or FP
destination and data **through the first completing HTIF store**, allowing
polling afterwards. The Dhrystone program writes its completion marker before
a 15-instruction function epilogue on Spike. Both sides stop counting at the
store. This comparison omits a separate record of every CSR or memory event.
Run message passing, fenced store buffering, AMO release/acquire and LR/SC
interference at waits 0, 1, 5 and 11. The two-control simulator schedules
both harts deterministically on a shared bus. Its order samples only a
subset of legal RVWMO executions. The fixtures are independent, bounded
checks in the spirit of the [RISC-V litmus suite](https://github.com/litmus-tests/litmus-tests-riscv).

## Historical architectural signature gate

Use [the exact ACT3 checkout](https://github.com/riscv/riscv-arch-test/tree/9bceaf5c02fa1131625bc6228b834e9e884c5801),
RISCOF, PyYAML and Spike. Point `ACT3` at that local checkout. Use fresh
output directories. The supplied discovery plugin has a broad ISA, so
list generation can emit extension diagnostics. Check the final selected
manifest. A list is neither a compiled image nor a passed test.

```sh
"$v/act3-list.sh" "$ACT3" "$out/selection"
python3 "$v/references.py" --act3-repo "$ACT3" \
  --testlist "$out/selection/list/test_list.yaml" --out "$out/ref"
python3 "$v/sweep.py" "$sim" "$out/ref/rv64i_m_I" "$out/integer" --limit 25000000
```

The filter includes the shared F/D folders with RV64 metadata. It excludes
Zcb and other extensions outside the selected ISA. Check 1,272 passing
reference results. Only trace headers are saved by this reference builder.
The signature comparator checks every word at wait bounds 0 and 5, records
each result, and refuses incomplete reference manifests. The unprotected
control omits PMP and updates A/D in hardware. Its historical Sv39 group
disagreed on 36 of 36 images. Use the protected preset in the follow-up
for the entire tree. It also checks PMP entry locks and region overlap.
RISCOF provides the list here. Spike supplies the actual signatures.
No Sail or current [ACT4](https://github.com/riscv/riscv-arch-test)
coverage or certification is implied. ACT4 requires a corresponding
machine description and Sail configuration. No separate differential
testing framework is needed for this trace format.

## Interrupt pending bits

After building the protected hart, run from the repository root with
an absolute output directory in `OUT`. The directed fixture raises UART
source 10 in the supervisor PLIC context while interrupts are masked.

```sh
python3 -B tests/sim/summit/seip.py "$PWD/rtl/SummitNyte/rv64gc/build/protected/VSummitHart" "$OUT/seip"
```

For `mip`, the destination of a CSR read sees the software bit OR the
external line. Only the software bit participates in the writeback of a
set or clear. The test drops the UART line after updating STIP, verifies
that SEIP drops with it, and checks explicit software assertion and
clearing under zero and variable memory delay. See the
[RISC-V machine interrupt rules](https://github.com/riscv/riscv-isa-manual/blob/main/src/priv/machine.adoc#L1277-L1293).

## Firmware and Linux

See [the boot recipe](linux/README.md). The simulator includes a boot ROM,
256 MiB of DRAM, timer and software interrupts and a minimal UART and
interrupt controller. This is a model of the devices used by the fixture.
It omits unrelated peripherals, privilege extensions and device features.

## Matched RV64 workloads

The [local builder](workloads/build.py) reads external trees, verifies
original input hashes and writes only to the chosen output. Supply the
Chapter 19 historical CoreMark and Dhrystone tree, Embench-IoT at
`0466a18e4f6b47e19598d7c6ba72916d54b68f65`, the Chapter 19 long
four-tap FIR fixture (its hash is checked), and the library prefix with
RV64 LP64D picolibc and libgcc. The original short DSP binary is RV32.
The FIR row uses a separate 1,024-output program. RV32 results are a
separate cohort. No benchmark sources or binaries are included.

```sh
python3 "$v/workloads/build.py" --originals "$ORIGINAL" --embench "$EMBENCH" \
  --libs "$CROSS_LIB" --fir "$FIR_SOURCE" --output "$out/work"
for file in "$out"/work/*/code.elf; do
    dir=$(dirname "$file")
    (cd "$dir" && sha256sum code.elf > elf.sha256) || exit 1
    spike -m256 --isa=rv64gc --priv=msu --log-commits --log="$dir/ref" "$file" || exit 1
    "$sim" --elf "$file" --spike "$dir/ref" --cycles 500000000 2>"$dir/control.log" || exit 1
done
```

Count the reset ROM and startup through the completing store.
Success is a mailbox value of one. Require the full checked trace, zero
unexpected traps and a matching count on every configuration. Embench
uses its own verification at one warm-up and unit calibration. Dhrystone
runs 20 iterations and checks its final data structures.
For CoreMark this is a one-iteration functional test. The local port uses
a pointer-sized integer, requires the kernel return and verifies the CRC
arguments delivered by the pinned source to its output routine. A pass needs
seed e9f5, list e714, matrix 1fd7, state 8e3a and final e714. The fixed timer
must also produce its short-run warning. This setup cannot produce a score.

The initial LP64D port retained a 32-bit pointer typedef. Its silent output
function hid both a type error and a short-run diagnostic despite a successful
return. Those 403,643-instruction runs are historical controls only.
The checked image retires 405,020 instructions through the mailbox.
Changing the expected matrix CRC from 1fd7 to 1fd6 in a scratch build
produced status 3 on the control and Paired hardware and a failing exit on
Spike. Debugging with just the instruction count would miss that error.
Use `--only coremark` to rebuild this case in a separate output directory.

See [the packed-window gates](CREST.md) for Crest4, Crest8 and Crest Twin,
including the two 100-iteration input sets, shared-load replay and the
separate system control.
