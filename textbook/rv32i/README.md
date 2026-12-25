# Chapter 19: RISC-V teaching cores

This standalone Chisel build is the upstream source for the RISC-V teaching
examples in *Structured Computer Architecture*. It preserves the original
`scabook` package names and listing line numbers. It does not replace the
existing ZeroNyte, TetraNyte, or OctoNyte projects under `rtl/`.

| Teaching model | Source and scope |
| --- | --- |
| Fetch and execute | `RiscvFetchExecute.scala`: direct Harvard-memory baseline |
| Four-stage pipeline | `RiscvPipelined.scala`: stall-on-hazard or forwarding, branch predictor options and optional Zmmul |
| Cached pipeline | `RiscvCachedPipelined.scala` and `L1Cache.scala`: textbook cache examples |
| Four-thread barrel core | `RiscvBarrel4T.scala`: round-robin scheduling and independent register contexts |

Use a JDK, sbt, Verilator and a C++ build toolchain. From this directory:

```sh
sbt test
sbt 'runMain generators.GenerateRiscvCores'
```

The tests cover decoder, ALU, immediate generation, prediction, fetch/execute,
both pipeline hazard configurations, and four independent barrel contexts.
The barrel smoke test bypasses caches. These tests do not certify the ISA or
claim ASIC timing; the existing architectural-signature fixtures remain in the
book repository. The original KryptoNyte build is separate.

## Attribution and release pin

The imported source and original teaching tests are from John Glossner's
[book commit bd19370](https://github.com/glossner/Structured_Computer_Architecture/commit/bd1937067dd405ef96442fed884b9f7395996696)
under Solderpad Hardware License v2.1 (see the repository LICENSE). The existing
KryptoNyte contributor history is untouched. Release tags for this directory
are separate from any production vector processor work.

The book keeps a byte-for-byte snapshot for offline TeX and Overleaf builds.
Make changes to pinned code here first and update the book only after tagging
the next tested release.

## Choosing the four-stage multiply path

With Zmmul enabled, set `enablePipelinedMul` explicitly when comparing
implementations. The default is the split multiplier. It registers sum
and carry vectors in EX and merges them in MEM/WB. With the option off,
the same `RiscvALU` used by the fetch/execute core forms the full result
in EX. Both configurations use the existing forwarding and register
writeback paths. This describes sharing the ALU implementation across
cores. It does not specify a synthesized count of multiplier cells.

In the original one-step pipeline the result selector chose the absent
second stage, replacing every product with zero. The repaired selector
requires an instantiated second stage. No additional stall or arithmetic
unit is needed. From this project run

```sh
sbt 'testOnly scabook.riscv.RiscvZmmulSpec'
```

This test checks retirement and stores, including 6 × 7 + 1 with zero,
one and four NOPs, all three high-word operations, truncation and an
immediate load-to-multiply dependency. It runs both multiplier choices
with forwarding on and off. The change is a candidate for a future book
snapshot. The released teaching snapshot remains separate.
