# Comparing D7 with and without a product pipeline

The control is [D7 at cf96c53](https://github.com/Ypologist/KryptoNyte/commit/cf96c53c486a8f6eac3fd42c0d21c43dc986346a).
The optional `d7mul` build implements the four RV32 products. See the
[change record and stage budgets](../../../../physical_design/asap7/D7MUL.md).
No divide, remainder or software changes to the control are needed.

## Reproduce the paired study

Start in the KryptoNyte root. Follow the [conformance setup](../../../../README.md)
and the [Chapter 19 input guide](https://github.com/glossner/Structured_Computer_Architecture/tree/1c784d1369a8e46ef147a1f536e0a0a83041d25a/Latex/chapter19/ilp).
Use Bash on a little-endian Linux host with Python 3.11+, pyelftools, a C++17
compiler, Spike with Zmmul and Zicclsm support, RV32I multilib GCC/binutils,
Clang, LLD and llvm-objcopy-21 version 21.1.8. Export `ORIGINAL` (original
CoreMark and Dhrystone tree with bench.ld), `PICOLIBC`, `EMBENCH`
(clean at 0466a18e4f6b47e19598d7c6ba72916d54b68f65) and `BOOK` (the
textbook RTL/Chisel directory with archived images). Provide your own
authorized copies. `ILP` points to the book's Latex/chapter19/ilp data
directory at the revision above. Use an empty external `OUT` directory
with at least 30 GiB for raw streams. In a fresh build the two simulators
come from this checkout.

```bash
export LC_ALL=C
export KRYPTONYTE_REPO_ROOT="$PWD" PYTHONPATH="$PWD/tests/riscof"
Z="$PWD/tests/sim/issue_study/d7mul"
S="$PWD/tests/sim/build"
rtl="$PWD/rtl/DeepNyte/rv32i"
mkdir -p "$OUT"
bash tests/sim/check_window.sh d7mul
(cd "$rtl" && sbt 'runMain scabook.riscv.GenerateDeep drain')
ISSUE_WIDTH=drain bash tests/sim/build_issue_sim.sh
c++ -std=c++17 -O3 -Wall -Wextra "$Z/check.cpp" -o "$OUT/check"
(ulimit -c 0 && python3 "$Z/test_checker.py" "$OUT/check")
for setname in fir archive suite
do
  python3 "$Z/build.py" "$ILP" "$OUT" "$setname" > "$OUT/build-$setname.log"
  python3 "$Z/run.py" "$ILP" "$OUT" "$S/drain_sim" "$S/d7mul_sim" \
    "$OUT/check" "$setname" --jobs 2
done
python3 "$Z/spike_fir.py" "$OUT" --archive
```

`build.py` checks the Chapter 19 source/library hashes and exact RV32I
control images. It prints every tool invocation. The common options are
`--target=riscv32 -mabi=ilp32 -ffreestanding -fno-builtin -nostdlib -fuse-ld=lld
-Wno-macro-redefined -T bench.ld` and either `-O1` or `-O3`. The ISA
switch changes from `-march=rv32i` to `-march=rv32i_zmmul`. Both use the
same RV32I support archives. Integer helper calls inside a prebuilt library
can therefore remain in either build. The program, startup, warmup, inputs,
compiler, linker script, host address and expected result stay fixed per pair.
Results from different ISAs need not have the same PC stream.

The simulator runs with the Chapter 19 zero-wait, zero-filled 4 MiB
scratchpad, byte-window data access and stop at the first nonzero
word written to the mailbox. Spike uses the matching image envelope
and adds `_zicclsm` to model that access policy. This makes no new
RTL extension claim. Check each new run against the program result and
dynamic instruction count from Spike, then independently replay every
PC, word, destination, register result, address, store mask and enabled
store byte through the exit store with `check.cpp`. The RV32I controls
must reproduce the original stream digests and measured cycle counts.
A mailbox pass means the program's own validation passed. It does not
guarantee equality of all intermediate state across two compilers or ISAs.
The four FIR programs and archived product image additionally receive
a full Spike PC, word and register-result comparison.

With saved controls, append `--archives "$original_streams" "$o3_streams"`
to `run.py`. It accepts only the book's exact `name.raw` and `name.issue1.raw`
hashes. `--existing` rechecks completed raw/log pairs instead of simulating
them again. A fresh FIR run still needs its textual retirement file. For this
study the control FIR executable came from the unfused `drain` build of
[a370ba8](https://github.com/Ypologist/KryptoNyte/commit/a370ba8563f48f5fc7e0ff58330d4e63d11dd81c)
with extra observer counters. The unmodified D7 synthesis inputs match the
original RTL manifest.

## Timing and output

Prepare `ASAP7_LIB`, `ORFS` and `ASAP7_OUT` as in the
[matched ASAP7 flow](../../../../physical_design/asap7/README.md).
Use the same source and cell order, flow and environment for both variants.

```bash
PD="$PWD/physical_design/asap7"
LEF="$ORFS/lef/asap7sc7p5t_28_R_1x_220121a.lef"
for design in drain d7mul
do
  "$PD/map.sh" "$design" RiscvSpeculative "$rtl/generated/$design"
  "$PD/sta.sh" "$ASAP7_OUT/$design"
  python3 "$PD/budget.py" "$ASAP7_OUT/$design" "$OUT/budgets/$design"
done
python3 "$Z/summary.py" "$ILP" "$OUT" "$ASAP7_OUT/drain" "$ASAP7_OUT/d7mul" \
  "$ASAP7_LIB" "$LEF"
```

Use `--focused` after just FIR and archive. The full summary checks
the two netlist hashes, equality of expanded constraints, image and stream
identities and per-PC counts. `timing.csv` separates register paths and
interfaces. `complete-programs.csv` records identities, counts and rates,
`complete-pairs.csv` gives execution times and break-even periods and
`totals.csv` groups only the 21 reproducible pairs per optimization level.
The helper counts cover instructions in `__mulsi3` and `__muldi3`, including
conditional branches and jumps within each symbol. The archived software
binary uses its 36-byte routine at offset 0x140. Changes outside helpers
include differences in call overhead, register allocation and code layout.

The new FIR diagnostic uses 1,024 outputs, 1,027 fixed samples, four
runtime coefficients and eight consecutive outputs per loop. The interval
starts just after the calling instruction retires and includes the return.
The checker verifies all 1,024 ordered result stores independently. Keep this
interval, its entire program and the archived 16-sample DSP program separate.
The archived images have no verified matching source build or optimization.
Neither archive nor diagnostic contributes to a 21-program mean.

## Rate and dependence diagnostics

Run the following after the two full FIR programs and gate.

```bash
python3 "$Z/products.py" "$S/d7mul_sim" "$OUT/check" "$OUT/products" --units 1
```

Each independent test grants 4,096 products on 4,096 consecutive cycles.
One test uses MUL alone. The other rotates the four signed and unsigned
low and high operations. Both complete in 4,115 cycles including setup and
exit. The repeated MUL dependence and alternating MUL/ADD dependence
each have 4,095 measured adjacent grant gaps of four clocks. Both
complete 4,103 instructions in 16,399 clocks. The checker compares the
entire instruction stream against Spike, including signed results.

Two additional arithmetic-only programs use the same 1,027 fixed
periodic samples and four coefficients as fir.c, resident in registers.
Each retires 7,168 kernel instructions including 4,096 products. The
first reduces each four-tap window in a chain. The second keeps four
independent output accumulators live. All 1,024 outputs in each case
are checked at retirement. The complete programs take 5,465 and
4,378 cycles respectively. Keep these schedules separate from the
compiled load/store-inclusive kernel. In products.csv, grant_span
includes the first and last product grant. retirement_span includes
the first and last kernel retirement. The full-program cycles field
includes setup and termination.

## Repeat the four local multiplier cuts

Read the [engineering record](../../../../physical_design/asap7/MUL4.md).
Keep the earlier `OUT`, `ASAP7_OUT`, `Z`, `PD`, `LEF` and `ASAP7_LIB` values,
including the complete shared and control results. Execute from this revision
of KryptoNyte so the same timing parser and reference checker serve all
three trials. Use fresh, absolute, external paths without spaces. The loop
creates three detached worktrees. The final timing-only query runs after
the unrestricted reports. It selects paths starting in the last arithmetic
registers and ending in the common result family.

```bash
set -eo pipefail
export LC_ALL=C
trialroot="$OUT/local"
sharedmap="$ASAP7_OUT/d7mul"
mkdir -p "$trialroot" "$OUT/raw-temp"
revs=(aa6699964959ac08c24865fa37fe0a84922ba4a1
      eb386c07a3a8d9c5cbc10506317e0a84e5b0fec9
      c9488ea5469f5752d6294b95fa6b102c9da3268c)
for i in 1 2 3
do
  d="$trialroot/$i"
  mkdir -p "$d"
  git worktree add --detach "$d/src" "${revs[i-1]}"
  (
    cd "$d/src"
    export KRYPTONYTE_REPO_ROOT="$PWD" PYTHONPATH="$PWD/tests/riscof"
    bash tests/sim/check_window.sh mul4
    cp tests/sim/build/mul4_sim "$d/sim"
    export ASAP7_OUT="$d/mapped"
    "$PD/map.sh" mul4 RiscvSpeculative rtl/DeepNyte/rv32i/generated/mul4
    "$PD/sta.sh" "$ASAP7_OUT/mul4"
    python3 "$PD/budget.py" "$ASAP7_OUT/mul4" "$d/budgets"
    python3 "$Z/products.py" "$d/sim" "$OUT/check" "$d/products" --units 4
    python3 "$Z/compare_lanes.py" "$OUT" "$d/z" "$d/sim" "$OUT/check" \
      --tmp "$OUT/raw-temp" --select fir dsp coremark dhrystone
  )
done
d="$trialroot/3"
(cd "$d/budgets" && design="$d/mapped/mul4" sta -threads 2 -no_init -exit "$Z/product_path.tcl")
python3 "$Z/compare_lanes.py" "$OUT" "$d/z" "$d/sim" "$OUT/check" \
  --tmp "$OUT/raw-temp" --resume --jobs 4
python3 "$Z/lane_report.py" "$OUT" "$OUT/products" "$sharedmap" \
  "$ASAP7_LIB" "$LEF" "$OUT/comparison" --trials "$trialroot"/{1,2,3} --chosen 3
```

For each pilot or full comparison the simulator runs on the existing
Zmmul code image. Compare the complete retirement digest, count and
signature against the independently checked shared execution. FIR
and archived DSP additionally compare individual Spike retirements.
Keep the versioned simulation executable alongside its receipts. A resume
requires that same executable. The script removes disposable raw copies
after comparing them, leaving the reference stream and small examples.

The report checks the exact generated manifests, the timing constraints,
three pilot sets and three sets of six diagnostics. See `time.csv` for each
program's absolute time, speedup and break-even period. `totals.csv`
excludes both FIR diagnostics and the archived DSP pair. `timing.csv`
and `stages.csv` retain endpoints and per-family budgets. The pilot
and arithmetic comparisons are in `pilots.csv` and `micro.csv`.

## Repeat the row exchange

Follow the [turnover record](../../../../physical_design/asap7/MULFLOW.md).
Use the same Bash session as above. Run these commands from this checkout,
with the completed local C at `$trialroot/3` and shared products in `$OUT`.
Preserve the shared executable at `$S/d7mul_sim`. A focused pass writes
`pilot.csv` and the resume verifies its receipts before running the rest.

```bash
set -eo pipefail
C="$trialroot/3"
F="$OUT/flow"
mkdir -p "$F"
product_trial() (
  core="$1"
  d="$2"
  export KRYPTONYTE_REPO_ROOT="$PWD" PYTHONPATH="$PWD/tests/riscof"
  export ASAP7_OUT="$d/mapped" LC_ALL=C
  bash tests/sim/check_window.sh "$core"
  cp "$S/${core}_sim" "$d/sim"
  "$PD/map.sh" "$core" RiscvSpeculative "$rtl/generated/$core"
  "$PD/sta.sh" "$ASAP7_OUT/$core"
  python3 "$PD/budget.py" "$ASAP7_OUT/$core" "$d/budgets"
  python3 "$Z/products.py" "$d/sim" "$OUT/check" "$d/products" --units 4
  python3 "$Z/compare_lanes.py" "$OUT" "$d/z" "$d/sim" "$OUT/check" \
    --tmp "$OUT/raw-temp" --select fir dsp coremark dhrystone
  python3 "$Z/compare_lanes.py" "$OUT" "$d/z" "$d/sim" "$OUT/check" \
    --tmp "$OUT/raw-temp" --jobs 4 --resume
)
product_trial mulflow "$F"
c++ -O3 -std=c++17 -Wall -Wextra "$Z/pairs.cpp" -o "$F/pairs"
python3 "$Z/pairs.py" "$F/pairs" "$OUT" "$C/products" "$F/pairs.csv"
cadence_cases=(--case one "$OUT/products" "$OUT" "$S/d7mul_sim"
               --case four "$C/products" "$C/z" "$C/sim"
               --case flow "$F/products" "$F/z" "$F/sim")
report_cases=(--case mul4 "$C" --case mulflow "$F")
python3 "$Z/cadence.py" "$F/cadence" "${cadence_cases[@]}"
python3 "$Z/flow_report.py" "$ASAP7_LIB" "$LEF" "$F/pairs.csv" "$F/comparison" \
  "${report_cases[@]}"
```

`cadence.csv` records five bins, the inclusive interval and the longest
run of four for each event. In straight-line code use only the kernel
PCs. On the compiled FIR count every grant during the retirement
interval, including discarded work. If the small FIR execution trace
was not kept, the script reruns only that image and checks its digest.
`time.csv` contains absolute times under both clock assumptions,
retirement bins, images, digests and eligible pairs. `totals.csv`
counts 21 programs per optimization. `micro.csv` keeps the six
diagnostics separate. `stages.csv` contains per-family stage delays
for every mapped register.

`pairs.cpp` follows the last architectural writer of each nonzero
register. For each ADD use its closest reaching low MUL, if any.
Report distance one with consecutive PCs separately from distance two,
three to four and more distant producers. Count two reaching products
once. `distinct_other` removes a double use of the product and writes
to x0. `destructive` counts eligible ADDs that replace their MUL result.
`sites` counts executed producer PCs, once per image and interval.
These are retirement-stream opportunities. They do not test row
alignment, speculative readiness or the availability of the next bank.

## Repeat the optional MUL and ADD combination

Use the same setup, function and control directories from the previous
section in this checkout. Keep the original images and simulation
receipts. The main control is mulflow. The record of the change is in
[MULADD.md](../../../../physical_design/asap7/MULADD.md).

```bash
P="$OUT/pair"
mkdir -p "$P"
product_trial muladd "$P"
python3 "$Z/cadence.py" "$P/cadence" "${cadence_cases[@]}" \
  --case pair "$P/products" "$P/z" "$P/sim"
python3 "$Z/fir_events.py" "$P/cadence" "$OUT" "$C/z" "$F/z" "$P/z"
python3 "$Z/flow_report.py" "$ASAP7_LIB" "$LEF" "$F/pairs.csv" "$P/comparison" \
  "${report_cases[@]}" --case muladd "$P"
```

The last report compares complete traces, expected results, FIR output
counts and hardware input identities. `fused` counts retired linked ADDs.
`operations` is the architectural count less `fused`. A link still needs
both reads, two issued positions, two writeback ports and two retirement
positions. `granted_pairs` includes speculative activity. `filter.csv`
counts full rows, pending but ungranted work, actual memory events and
retired opcodes during the compiled filter. The counts overlap.

## Compare eight and sixteen resident rows

Use the preceding controls and the same Bash session. Keep `$F`
(Flow), `$P` (Pair), `$C` (local C) and all their inputs. Each new
case first runs the real sbt, lint, ELF and Spike gate. The two
larger windows are independent settings. See the
[window change record](../../../../physical_design/asap7/MULFLOW64.md).

```bash
W="$OUT/window"
F64="$W/flow"
P64="$W/pair"
mkdir -p "$F64" "$P64"
product_trial flow64 "$F64"
product_trial pair64 "$P64"
python3 "$Z/flow_report.py" "$ASAP7_LIB" "$LEF" "$F/pairs.csv" "$W/comparison" \
  "${report_cases[@]}" --case muladd "$P" --case flow64 "$F64" --case pair64 "$P64"
python3 "$Z/window_paths.py" "$W/selection" "$F" "$F64" "$P" "$P64"
```

`window_paths.py` recognizes the two generated names for the
LaneMultiplier instances. It reads the same netlists, SDC and flop maps.
The resulting `select.csv` covers only final product selection. Use
`comparison/timing.csv` for whole-core clock and interface estimates.

Use Verilator 5.032 with the per-core build directories produced above.
The loop rebuilds any missing archive from its generated RTL.
The probe binds to the internal names
of this elaboration. It requires neither new ports nor a different
synthesis build.

```bash
for core in mulflow flow64 muladd pair64; do
  if ! test -s "$S/${core}_obj/VScalar__ALL.a"; then
    ISSUE_WIDTH="$core" bash tests/sim/build_issue_sim.sh
  fi
  mkdir -p "$W/probe/$core"
  make -C "$S/${core}_obj" -f VScalar.mk -f "$Z/window_probe.mk" window-probe \
    DRIVER="$PWD/tests/sim/issue_sim.cpp" OBS="$W/probe/$core/observer"
done
cases=(--case mulflow "$F" --case flow64 "$F64" --case muladd "$P" --case pair64 "$P64")
python3 "$Z/window_profiles.py" "$W/probe" "${cases[@]}"
python3 "$Z/window_profiles.py" "$W/probe" "${cases[@]}" --check
python3 "$Z/cadence.py" "$W/cadence" \
  --case flow64 "$F64/products" "$F64/z" "$F64/sim" \
  --case pair64 "$P64/products" "$P64/z" "$P64/sim"
for model in four flow pair; do
  for opt in o1 o3; do
    d="$model-$opt"
    if test -s "$P/cadence/$d/execution"; then
      ln -sfn "$P/cadence/$d" "$W/cadence/$d"
    fi
  done
done
python3 "$Z/fir_events.py" "$W/cadence" "$OUT" "$C/z" "$F/z" "$P/z" \
  --large "$F64/z" "$P64/z"
```

Keep `$P/cadence/cadence.csv` for the previous 104 records. The 52 new
ones are in `$W/cadence/cadence.csv`. The new `filter.csv` covers
both sizes and includes the older controls. The 32 small observer runs
compare binary traces, retirement cycles and counters with the original
simulation. `--check` validates saved runs without executing them again.
`profiles.csv` gives both program and retirement intervals. In
`histograms.csv`, a missing bin denotes zero clocks. Sampled readiness
is masked by pending and cleanup. Eligibility also considers reserved
writeback slots. One normal grant per eligible bank plus any linked
ADDs must reproduce the actual issue mask population on every edge.
