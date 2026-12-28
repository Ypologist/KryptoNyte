# Rebuild a measured processor without changing its source

Use [the lock](replay_lock.json) for the Chapter 19 and 20 replay. The
build settings are an overlay on a specific commit. Preserve the source
revision, `source.json`, `build.patch` and the generated RTL fingerprints
alongside each receipt. Never run a clean build in a worktree containing
the original measurements.

## Generate the same design

Use Linux x86-64 and Python 3.12 or newer for the export. The normal
processor projects retain their existing sbt entry points. Install the
archives from the lock in separate directories, after checking their
SHA-256 values. Keep the original filenames for `--archives`. Select the
specified JDK and sbt launcher and set `CHISEL_FIRTOOL_PATH` to the
directory **containing** `firtool`. Use the project toolchain setup for
Spike, RISCOF, the RISC-V compiler, Verilator and the public test suite.
Keep paths absolute. A source export contains no virtual environment,
downloaded tools or private benchmark artifacts.

~~~bash
repo=$PWD
export JAVA_HOME="$tools/jdk25" CHISEL_FIRTOOL_PATH="$tools/fir162/bin"
export PATH="$tools/sbt214/bin:$JAVA_HOME/bin:$CHISEL_FIRTOOL_PATH:$PATH"
java -version
firtool --version
verilator --version
rev=f744d26efe45b7bc8c0bc763674a387890eea704
python3 -B tests/sim/replay_build.py "$rev" "$scratch/widths"
export KRYPTONYTE_REPO_ROOT="$scratch/widths"
export PYTHONPATH="$KRYPTONYTE_REPO_ROOT/tests/riscof"
export RISCV_TOOLCHAIN_ROOT="$repo/.venv/tools/deps/usr"
export RISCV_ARCH_TEST_ROOT="$repo/.venv/tools/riscv-conformance/riscv-arch-test"
export RISCV_PLUGIN_ROOT="$repo/.venv/tools/riscv-conformance/riscof-plugins"
export PATH="$repo/.venv/bin:$repo/.venv/tools/riscv/bin:$RISCV_TOOLCHAIN_ROOT/bin:$PATH"
(cd "$scratch/widths" && bash tests/sim/check_issue.sh)
python3 -B tests/sim/replay_build.py --check "$scratch/widths" \
    --archives "$downloads" --maven "$maven"
~~~

`maven` is the directory above `org/chipsalliance` in the resolved Maven
cache. `--archives` and `--maven` are optional local integrity checks.
The exporter accepts only a full source commit and a new directory. It
checks the original build strings and records the SHA-256 of every
exported file before and after applying the overlay. Check the dump with
`git apply --reverse --check build.patch` in the export. The verifier
checks all recorded files and the patch. It allows new files such as
simulator output. A matching receipt proves file identity. It does not
replace the architectural, image or timing tests.

Both profiles use Scala 2.13.18, Chisel 7.17.0 and the corresponding
full-version compiler plugin. This Chisel release [pins CIRCT
1.162.0](https://github.com/chipsalliance/chisel/blob/v7.17.0/etc/circt.json).
In DeepNyte revisions with optional FP sources, sbt 2 checks the
entire build definition even when FP is disabled. The current export
calls both source selectors with explicit parentheses. It preserves
the selection condition and the Scala files. Check the two source lists
with `show Compile / unmanagedSources` with and without `-Ddeep.fp=true`.
Set `HARD_FLOAT` to the pinned checkout for the enabled case.

Use `--profile bridge` with sbt 1.13.2 to test the frontend independently
of the move to sbt 2.1.4. The `current` profile splits multi-task sbt
calls into separate invocations. In SummitNyte, the first Terrace walker
test requests one generator. The versions that also build the cache
run the original fixed or selectable walker first, under the same
`ELABORATE` guard. The thin client interpreted adjacent
arguments as one task on the original command line. No Chisel source,
test program or simulator option changes. For example, the equivalent
width-one run in `rtl/DuoIssueNyte/rv32i` is

~~~bash
sbt --batch 'show scalaVersion'
sbt --batch 'runMain scabook.riscv.GenerateIssue 1'
sbt --batch test
head -1 generated/1/RiscvSingleIssue.sv
~~~

For the RV64 single-hart build use the matching source commit and
`bash tests/sim/summit/build.sh` followed by the existing
`python3 tests/sim/summit/regression.py --act "$act" --out "$results"`. Pass
`--sim` when using a nondefault simulator. The test compares directed
integer/FP and Sv39 architectural streams plus the supplied ACT3
signatures at two memory delays. Count excluded extensions separately.
A hart result does not establish Linux boot, cache or SMT coverage.

## Separate lowering, mapping and timing

1. Hold the Chisel source, top, parameters and inputs fixed. Compare
   the generated file list, raw file hashes and full RTL bodies. To
   diagnose a banner-only difference, compare a second digest with
   just the first firtool version line normalized in memory. Always
   simulate and map the unmodified output. Retain both digest sets.
2. Hold generated RTL fixed while changing Yosys. Set `ASAP7_ABC`
   explicitly to the same executable on both runs. Then change ABC
   at fixed Yosys. Record hashes of the binaries and commands. The
   [mapping recipe](../../physical_design/asap7/README.md) uses the
   native `read_verilog -sv` flow. Run it in a fresh directory at
   each point. The control uses the 126-cell RVT TT view. Test OA, AO
   or both as separate factors using the indicated `--view` for the
   library builder and report.
3. Keep the resulting netlist fixed to compare STA engines. Verify the
   constraints, register inventory, endpoint names, units, slack,
   total cell area against the LEF and electrical violations. Use the
   period from a clocked setup path, including clock-to-Q and setup.
   The ABC delay covers a different boundary. The primary period is
   register-to-register. Report the unrestricted period as well.
   Neither is an extracted physical clock.
4. Compare the exact image SHA, output, retirement count, trace digest
   where available and cycles for each workload. Compute the estimated
   milliseconds as `cycles × period_ps / 1e9`. When comparing suites
   sum execution times over the same inputs. Report total retirements
   divided by total cycles separately from geometric mean IPC.

The lock distinguishes source revisions from their locally compiled
binaries. The quarterly OpenROAD revision identifies its exact OpenSTA
submodule for the standalone clocked timing check. Mapping and standalone
STA do not require a placed design. Keep any subsequent placement,
routing and parasitic extraction results separate.

## Check the original one-thread cache controls

The archived Spatial driver stops as soon as the host word reaches
backing memory. In the architectural tests the exit code repeats a
store, a backward jump and an AUIPC while that word is in flight.
The original driver rejects the repeated register write. A second
problem can survive a correct exit-loop check. The host bank may
drain ahead of a different bank that holds a retired signature store.

Use [replay_spatial.py](replay_spatial.py) only on the two pinned
one-thread, eight-bank exports. Build the unmodified simulator first.

| Revision | Preset |
|---|---|
| `fccd777af02b52c540caac32c057196ec56997b3` | `hierarchy` |
| `c6e588b799e3e8bd6ed3a1efadb1f8d1115a52a2` | `read-pair` |

~~~sh
# Run from the tooling checkout. Set ROOT, ACT, OUT and PRESET first.
(cd "$ROOT" && bash tests/sim/summit/build-spatial.sh "$PRESET")
python3 -B tests/sim/replay_spatial.py "$ROOT" "$ACT" "$OUT" --jobs 2
(cd tests/sim && python3 -B -m unittest test_replay_spatial)
~~~

Use the current export, Verilator 5.032, GCC, GNU Bash, a fresh POSIX
output directory and the same HardFloat and RISC-V tools as the
original gate. Set `VERILATOR_ROOT` if its headers are outside
`/usr/share/verilator/include`. The reference directory contains
the pinned ACT3 ELF, signature and compressed Spike event trace
for each test. The checker verifies the corpus, excludes twelve Zcb
cases and locks all 159 per-image exit records.

The separate observer links to the existing Verilated object archive.
At retirement it checks every event from the first mailbox store
against that image's exit loop. Each bank holds one posted write.
The observer matches its address and data at the backing handshake.
If earlier data writes remain, normal clocks continue until they drain.
The observer cannot supply a store, alter ready or change a register.
A timeout, unexpected side effect or mismatched signature fails the gate.
Inspect `change.diff`, `objects.json` and `signatures/gate.tsv` in the
output directory. The signature log gives extra clocks after visibility.

These are signature checks at two waits with an additional check of
the exit sequence. Use the original executable for benchmark timing
and full program comparisons. Keep the extra drain count separate
from the measured benchmark interval.

### Which test set?

Use the first SummitNyte ACT3 subset from
[riscv-arch-test at 9bceaf5](https://github.com/riscv/riscv-arch-test/tree/9bceaf5c02fa1131625bc6228b834e9e884c5801).
The [discovery script](summit/act3-list.sh) supplies the per-test ISA
and macros. The original subset selected the direct `rv64i_m/<extension>/src/*.S`
children for I, M, A, C, F and D. It contains 171 ELF and signature pairs
before filtering. Each basename starts with its extension and an underscore.
For example, one set of inputs is `A_amoadd.d-01.elf`,
`A_amoadd.d-01.signature` and `A_amoadd.d-01.trace.gz`.

The reference used Spike with the individual test ISA, `-m256 --priv=msu`,
commit logging and `+signature-granularity=8`. Keep the complete compressed
log through the exit loop. The larger [protected-core sweep](summit/README.md)
retains only log headers and cannot supply this input.

The exact comparison expects the original archive. It takes the SHA-256
of GNU `sha256sum` lines in bytewise basename order, first the ELF files,
then the signatures. The expected digest is
`4ca56c33108526ecd4e326e7d7b0cafb2a0ec21b6ef134ebc363184d6a9c2b4a`.
Recompiling with a different path recorded in debug information can
change the ELF digest. Keep such a run separate. The test programs,
binaries, Spike logs and build products stay outside this repository.
