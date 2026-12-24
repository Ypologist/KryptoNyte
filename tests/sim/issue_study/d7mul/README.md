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
