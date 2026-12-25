# DeepNyteFp

This optional RV32 design extends [DeepNyte Flow32](../../../rtl/DeepNyte/rv32i/README.md).
It retains four integer issue banks, four pipelined products, 80 integer
names, 32 ROB positions and at most four architectural retirements per clock.

## Where instructions go

- A floating instruction takes an ordinary ROB slot. Its integer lane
  computes an address or captures a source integer. An integer destination
  uses the delayed load result and wakeup path. An effective address cannot
  bypass as a conversion result.
- A pending bitmap orders floating slots relative to the head. One
  [FmaPipe](../../../rtl/SummitNyte/rv64gc/src/main/scala/scabook/riscv/FmaPipe.scala)
  accepts independent S/D additions, subtractions, products and fused
  operations at interval one. Its seven registers carry data, flags and a
  ROB/destination tag. Busy bits interlock RAW and WAW. In-order FP
  launch protects WAR. A returning value can feed a new input immediately.
  This second launch consumes no extra architectural slot.
- The committed and speculative files each contain 32 64-bit values.
  Both reset to zero. A squash discards pending and completed work,
  cancels the pipe and copies committed state into the speculative file.
  Each completed arithmetic slot holds its own result and exception flags.
- Every FP instruction ends a retirement prefix. A registered head request
  holds an assist stable. Comparisons, moves, sign operations, classification,
  conversions and iterative divide/square root serialize younger FP launch.
  In-order acceptance updates the register file and ORs flags into `fflags`.
  IEEE flags do not trap. Illegal encodings, disabled FP and rejected
  transfers use the ordinary precise halt interface.
- `fcsr`, `frm` and `fflags` support register and immediate CSR operations.
  `mstatus` models FS and the derived dirty indication for startup only.
  FS resets to Off. Unsupported CSRs and reserved rounding modes trap.
  There is no complete privileged CSR bank, interrupt or trap handler,
  integer division, compressed instruction, cache or MMIO device.
- The single ordered port has a high-word sideband for FLD/FSD. A double
  takes one atomic 64-bit transfer in place of a scalar transfer. Validate
  the entire span before writing either word. An FP store supersedes the
  preceding integer forwarding candidate. Cross-class consumers go through
  committed memory. Strict mode requires natural alignment. The separate
  byte-window scratchpad permits unaligned accesses.

See the RISC-V [F](https://docs.riscv.org/reference/isa/v20260120/unpriv/f-st-ext.html)
and [D](https://docs.riscv.org/reference/isa/v20260120/unpriv/d-st-ext.html)
chapters. The unit uses Berkeley HardFloat `269c45fb57d39e6f9ffa9470b649a4cab978736e`
through SummitNyte's existing preparation script and wrappers.

## Checking the core

Use the repository's RISCOF setup with Spike 1.1.1-dev, RISC-V GCC
14.2.0, Verilator 5.032, sbt 1.12.9 and Python 3 with pyelftools.
Choose a fresh output path outside the repository. Use ACT3 checkout
`9bceaf5c02fa1131625bc6228b834e9e884c5801`.

```sh
export RISCV_ARCH_TEST_ROOT=/path/to/riscv-arch-test
tests/sim/deepfp/check.sh /path/to/scratch/deepfp
```

The individual entry points are `generate.sh` (sbt `-Ddeep.fp=true`),
`build.sh` (lint and Verilator with Chisel assertion layers), `directed.py`,
`references.py` and `replay.py`. Flow32 supplies 44 integer and product
ELFs and Spike retirement logs. Replay them with immediate and varying
0–6-cycle responses. For F/D, assemble 342 F and 679 D sources with XLEN
32 and FLEN 64. ACT3 temporarily enables compressed padding. A scratch
copy of its header selects `norvc`. Some double signature stores use a
four-byte offset. Select `Zicclsm` for the build and Spike, and
`DEEP_FP_BYTE_WINDOW=1` for the RTL. Compare every signature byte at both
wait settings. This differential test does not establish certification.

Two directed programs check signatures at four wait settings. Another
19 cases check the older store, untouched younger bytes, precise PC,
cause and value, write count and flags at two settings. Bus faults are
injected by the adapter. The chain test requires eight successive launches,
dependency bypass and cancellation. Its zero-wait run had three bypasses,
one cancellation, 42 retirements and 150 clocks. This burst does not
establish a sustained one-product-per-clock retirement rate.

## Rebuilding the FP-using Embench programs

Use the Chapter 19 `ilp/inputs.csv` sources. Export `ORIGINAL` (including
`bench.ld`), `PICOLIBC`, and `EMBENCH` at revision
`0466a18e4f6b47e19598d7c6ba72916d54b68f65`. Supply Picolibc and GCC
multilibs for `rv32i/ilp32` and `rv32ifd/ilp32d`.

```sh
tests/sim/deepfp/run_workloads.sh "$BOOK/Latex/chapter19/ilp" "$OUT"
python3 tests/sim/deepfp/helpers.py "$SOFT_PAIRS" "$OUT/analysis"
```

`SOFT_PAIRS` contains the original o1 and o3 directories with `code.elf`,
`code.bin`, `verified.json` and retired-PC `frequencies` per image.
Helper counts are exclusive by PC, so integer callees stay in their own
bucket. Binary-only archives without symbols lack this attribution.

Clang/LLD 21.1.8 builds each image with `-O1` and `-O3`,
`-march=rv32ifd_zicsr_zmmul -mabi=ilp32d -ffp-contract=off`. Native and
target programs run Embench's verifier. The interval starts at the first
instruction, includes two FS startup instructions, warmup and validation,
and ends at the success mailbox store. Each target image must pass its
own Spike mailbox and count check. The independent log comparison adds
a Spike-only reset prelude outside this interval to match the zero FPR
reset. Otherwise callee-save prologues spill Spike's initial all-ones values.
Check PCs, instruction words, integer and floating writes including f0,
flags, addresses and store values. `rtl.raw` adds six 32-bit words to the
usual seven fields for FP address, low and high store words, fcsr with
a write bit and both result words. Keep generated files local.

Use [the existing TT library and scripts](../../../physical_design/asap7/)
after exporting `ASAP7_LIB` and `ASAP7_OUT`.

```sh
physical_design/asap7/map.sh deepfp DeepNyteFp rtl/DeepNyte/rv32i/generated/fp
physical_design/asap7/sta.sh "$ASAP7_OUT/deepfp"
```

The mapped TT register path is 3,640.2654 ps from captured operand
`a[1]` to `speculative_0[22]`. It also limits all paths. At a 1,000 ps
test clock setup slack is −2,640.2654 ps. Cell area is 37,699.33 µm².
These are pre-layout estimates. Timing closure has not been demonstrated.
