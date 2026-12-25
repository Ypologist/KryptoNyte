# Scalar RV32I with Zmmul

Select a product implementation at elaboration. Existing RV32I entry points
retain their defaults. Product decode accepts OP, funct7 1, funct3 0 through 3.
MUL takes the low word. MULH, MULHSU and MULHU take the high word of signed
by signed, signed by unsigned and unsigned by unsigned products, respectively.
There is no added DIV, REM, fused instruction or custom encoding.

## Which design to use

| Family | Product path and evidence |
| --- | --- |
| `textbook/rv32i` | Keep the existing fetch/execute, four-stage (including the repaired nonpipelined setting), cached and barrel sources. The snapshot regression is a separate test. |
| ZeroNyte, TetraNyte, OctoNyte | Use their `rv32i_Zmmul` projects. Zero and Tetra reuse the combinational unit. Octo delays its product four edges to align with writeback. This delay alone does not split the arithmetic. The cache wrappers now select the right product and context. Tetra's Zmmul path no longer divides. The separate RV32IM projects are unchanged. |
| DuoIssueNyte 1–4, Staged, ReorderNyte | `ScalarProduct.single` selects the result of a signed 33 by 33 product at the ordinary execute boundary, once per integer lane. |
| Cycle | `ScalarProduct.split` registers four 17-bit digit products and the function at EX1, then combines at EX2. A memory wait freezes both halves with their instruction. |
| SpecuNyte, QuadReorderNyte, DeepNyte | `Window(zmmul = true)` selects the single operator on the normal execute path, or the split operator with the sliced D7 path. Usual destination, age, completion, recovery and precise retirement still apply. |
| SimulNyte and Solo | The four shared integer lanes each have a split operator. The thread grant selects both operands and the existing owner selects the result. There are four units total for 1, 2 or 4 harts. |

The named `d7mul`, `mul4`, `mulflow`, `muladd`, `flow64` and `pair64` experiments
already implement multiplication. Keep those generators as they are. In
particular, Flow32 (`mulflow`) has four arithmetic stages in each lane.
SummitNyte already includes integer multiply as part of RV64GC. An experiment
using another scheduler or predictor can select the same scalar parameter,
but the specific replays below are the measured set.

## Reproduce the hardware checks

Use the repository RISCOF environment, RV32I architectural test checkout,
Spike, a multilib RISC-V bare-metal GCC, sbt, Verilator and the build tools
in the existing project guides. SMT also uses OpenSSL development headers.
From the repository root, start with one example. The first invocation
regenerates the common 44 Spike references with the existing Flow32 gate.

```sh
bash tests/sim/check_scalar_zmmul.sh 1
bash tests/sim/check_scalar_zmmul.sh --reuse staged cycle 2 3 4 ooo
bash tests/sim/check_scalar_zmmul.sh --reuse specu unified early combined balanced pair32 quad32 quad64
bash tests/sim/check_scalar_zmmul.sh --reuse deep retimed tag scout simul1 simul2 simul4 solo1 solo2 solo4
(cd rtl/DuoIssueNyte/rv32i && sbt test)
(cd rtl/ReorderNyte/rv32i && sbt test)
(cd rtl/DeepNyte/rv32i && sbt 'testOnly *TagZmmulPrecisionSpec')
(cd textbook/rv32i && sbt test)
```

The wrapper generates Chisel, lints and builds the Verilator models. For
example, it runs `sbt 'runMain scabook.riscv.GenerateDeep tag zmmul'` in
`rtl/DeepNyte/rv32i` followed by `ZMMUL=1 ISSUE_WIDTH=tag bash tests/sim/build_issue_sim.sh`
at the root. New outputs use `generated/zmmul` and a distinct simulator name.
Run `--reuse` only with current references. Each active hart checks the
same ELF against Spike at waits 0 and 6, including signature and retirement
comparisons. The 38 base, two additional base and four multiply tests are
supplemented by `mul_hazards.S` with 17 independently checked signature words.
The precision test exercises recovery and reuse with a live product.
This is bounded regression evidence.

For the historical generators use a clean worktree. They may refresh tracked
generated files. Do not include generated output in source commits.
The legacy replay used firtool 1.62.1 and sv2v 0.0.13 on PATH.

```sh
for core in zeronyte-zmmul zeronyte-zmmul-cache tetranyte-zmmul octonyte-zmmul; do
  bash tests/run_riscv_conformance_tests.sh --processor "$core" || exit 1
done
python3 tests/sim/check_legacy_zmmul.py "$out/legacy" zero cache tetra octo
(cd rtl && sbt 'tetraNyteZmmul/testOnly *CacheZmmulSpec' 'octoNyteZmmul/testOnly *CacheZmmulSpec')
```

Set `out` to a scratch directory first. All four adapters use `-mno-relax`
and Spike runs the exact DUT ELF with `--isa=rv32i_zmmul`. The RISCOF M
classification selects product tests only. These adapters expose signatures
and cycles. They lack the newer retirement trace and precise illegal-instruction
port. Unsupported divide/remainder writes are suppressed. The two barrel cache
wrappers have direct Scala tests only. The dot diagnostic checks all 16 prefix
sums, using one active context at a time. Its instruction counts come from
Spike. Avoid inferring multi-hart throughput or cache performance from it.

## Representative timing and workload replay

Use the Chapter 19 `ilp/coremark.csv` manifest and its validated images.
Build the original RV32I simulators separately for `--control`. Run the
same RV32I image on both implementations and the product image on the
enabled implementation. The two ISA builds have different retirement counts.
The book archive separates this short check from the 100-iteration timed loop.

```sh
python3 tests/sim/scalar_coremark.py "$manifest" "$images" "$out/controls" --control issue1 tag simul2
python3 tests/sim/scalar_coremark.py "$manifest" "$images" "$out/results" issue1 tag simul2
physical_design/asap7/map.sh tagz RiscvSpeculative "$PWD/rtl/DeepNyte/rv32i/generated/zmmul/tag"
physical_design/asap7/sta.sh "$ASAP7_OUT/tagz"
```

Follow the ASAP7 guide to set `ASAP7_LIB` and `ASAP7_OUT`. Compare the
clocked mapped TT register paths, disclose the limiting all-path estimate,
and multiply cycles by the period of each respective implementation.
The split path preserves the bypass schedule but can lengthen the clock.
These are pre-layout estimates with ideal clocks.
