# DuoIssueNyte RV32I

`RiscvSuperscalar2Way` is a single-hart, single-thread implementation of
Chapter 19's in-order superscalar example. `RiscvSingleIssue` instantiates the
same pipeline with one slot. The [width study](STUDY.md) includes three- and
four-slot instances with identical issue rules. All compile the public KryptoNyte
[teaching core](../../../textbook/rv32i) constants, decoder, immediate
generator and ALU in place. The original sources, authorship and release pin
are unchanged. The ELF adapter uses KryptoNyte's sparse memory and loader.
The conformance plugin uses ZeroNyte's RV32I YAML, model macros and linker script.

## Pipeline and boundary conditions

1. **IF** starts at `0x80000000`. Combinational instruction memory returns
   consecutive 32-bit words at any word-aligned PC, each with an error bit.
   After partial issue, the unused suffix stays at the front of the window.
2. **ID** selects the longest legal prefix. In the dual core, two ALUs and a 4-read, 2-write
   register file can handle two independent instructions. A same-group RAW
   or WAW, second memory operation, or preceding control transfer or known
   fault splits the group. WAR is legal. A pending EX load holds its consumers.
   x0 always reads zero. There is no same-group result chaining.
3. **EX** forwards retiring writes to both operands. ID also bypasses WB.
   Control predicts fall-through. A taken transfer or fault discards younger
   work. JALR clears bit zero and taken targets must be word aligned.
4. **MEM/WB** retires in increasing slot order. Only one naturally aligned
   little-endian data access is possible per cycle with `byteWindow` low. The byte address on the
   port is word aligned. Zero mask reads a word and nonzero mask selects
   store bytes. Hold the entire group with stable outputs until ready.
   Commit stores only on `valid && ready && !error`. A fault wins over
   younger redirects. Only the successful older prefix retires.

For textbook benchmarking only, tie `byteWindow` high throughout execution.
The same single port then addresses consecutive bytes at the unmodified
effective address, with the first byte in bits 7 through 0. The scratchpad
supports unaligned accesses, including those spanning two words. All
architectural tests use the strict port with `byteWindow` low.

A synchronous exception halts until reset. `trap` gives PC, RISC-V cause and
faulting address or instruction. The environment uses machine ECALL cause 11.
EBREAK, illegal instructions, instruction and data access faults, and target or
data alignment faults are supported. FENCE requires no extra action on this
ordered port. No privilege machinery, CSRs, interrupts, Zifencei, compressed
instructions, hardware multiply/divide, self-modifying code support, caches,
or multi-hart coherence. The ELF adapter is a zero-filled sparse direct memory
with immediate response. Chisel tests supply waits and access errors.

`retire` reports valid PC, instruction, destination, data and taken flag per
slot. Destination zero means no architectural write. `issued` counts accepted
instructions. `block` gives one issue reason per cycle, in numeric order from
zero through nine, full group, refill, RAW, WAW, data port, control, load use,
redirect, memory wait, stop. A partial group can still make progress.

## Reproduce

Use sbt 1.12.9, Scala 2.13.18 and Chisel 7.15.0. From this directory, run

```sh
sbt test 'runMain scabook.riscv.GenerateIssue 2'
verilator --lint-only -Igenerated/2 --top-module RiscvSuperscalar2Way generated/2/RiscvSuperscalar2Way.sv
```

The complete harness requires Bash, GNU timeout, a C++17 toolchain, Verilator
(tested with 5.032), RISC-V GCC and binutils supporting RV32I/ILP32, Spike
with commit logging, dtc and the repository's RISCOF environment. Run
`uv sync --frozen` and use the repository's conformance prerequisites.
The tested revisions were riscv-arch-test `old-framework-3.x` at `9bceaf5c`,
riscof-plugins `940f5de6`, Spike `7b0bced8` and RISCOF 1.25.3.
Use the normal repository paths or set `RISCV_ARCH_TEST_ROOT`,
`RISCV_PLUGIN_ROOT`, `RISCV_TOOLCHAIN_ROOT` and PATH. From the repository root, run

```sh
tests/sim/check_issue.sh
```

This runs clean Chisel tests, generates all four cores, builds and lints generated
SystemVerilog, and compares the paired ELF and architectural programs with
Spike. To repeat just one full RISCOF target, run

```sh
tests/run_riscv_conformance_tests.sh --processor duoissuenyte
tests/run_riscv_conformance_tests.sh --processor singleissue
tests/run_riscv_conformance_tests.sh --processor issue3
tests/run_riscv_conformance_tests.sh --processor issue4
```

With the tested suite each target runs all 38 `rv32i_m/I` programs plus
`hints/src/fence-01.S` and `privilege/src/misalign1-jalr-01.S`. The latter
exercises JALR bit-zero clearing. Other hints require Zicsr. Privileged
trap-handler tests require features outside this core. These tests provide
bounded evidence, with no certification or timing claim.

Both simulators run the same ELF built with `-mno-relax` to avoid compressed
padding. Every signature must be nonempty and match. The checker skips Spike's
boot ROM and compares every retired PC, instruction and register write through
the first nonzero tohost store. This excludes any younger instruction retiring
on the same edge from the sample. Compare the cycle and slot columns in
`target/{pairs,width_stress}.{1,2,3,4}.trace` here. RISCOF retains per-test `dut/retirement.trace`,
`dut/retirement.log`, `ref/spike.log` and HTML reports under
`tests/output/conformance/<target>`. All build and run products are ignored.

See [staged width-one forwarding](../../../physical_design/asap7/RETIMING.md) for the optional `staged` configuration and its Spike and timing checks.
