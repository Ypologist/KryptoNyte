# VectorNyte

VectorNyte is KryptoNyte's single-thread RISC-V vector project. This first
milestone is a standalone execution slice, not yet an RV32 hart or a compliant
Zve32x implementation. It is independent of the existing textbook scalar
release and of the private legacy vRISC tree.

## What runs now

- 32 architectural vector registers, VLEN 128, LMUL 1, and four 32-bit elements
  per register. There is one hardware context.
- Assembler encodings for `vsetivli`, `vmv.v.x`, `vadd.vv`, `vslidedown.vi`,
  and `vmv.x.s`; the vector configuration is e32,m1,tu,mu, unmasked.
- The single-issue test interface takes an instruction word and the scalar
  operand. It returns scalar writeback or an illegal-instruction result.
  Issue and retirement handshake together. Vector state changes only when the
  instruction is accepted. Inactive tails are preserved; an unsupported
  `vsetivli` configuration sets `vill` and clears `vl`.
- Self-contained tests cover arithmetic wraparound, v31, `vl` clipping,
  tail undisturbed behavior, zero length, unsupported operations and
  configuration recovery, and retirement backpressure.

From this directory, with a JDK, sbt, Verilator and a C++ toolchain:

```sh
sbt test
sbt 'runMain vectornyte.GenerateVectorNyteSlice'
```

## Next milestone

Connect the slice to a single-thread scalar hart using an explicit issue and
retirement boundary. Start with standard unit-stride vector loads and stores
and a bare-metal ELF that runs to completion without host execution of model
instructions. Define alignment, fault/restart, and ordering behavior before
adding decoupled memory. Add masks, element widths, register groups, vector
CSRs and reference-model tests before calling the core Zve32x. Keep matrix,
tensor and any eight-thread design separate until the scalar/vector contract
works. The four-element register implementation is for bring-up, not a
physical-design claim.
