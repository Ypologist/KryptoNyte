# VectorNyte One

VectorNyte One is a single-thread, single-issue, in-order RV32I bring-up hart
with four 32-bit vector lanes. It boots a bare-metal program, adds two vectors,
checks the four results in scalar code and stops. The tests exercise a defined
instruction subset. They establish neither RV32I nor Zve32x conformance.

## Run the example

Run these commands in `vector/VectorNyte` inside the KryptoNyte checkout.
See [Tools](#tools) for the build, simulation and assembler requirements.

```sh
sbt 'testOnly vectornyte.VectorNyteOneSpec -- -z ELF'
sbt test
```

The first command runs [add.S](src/test/resources/one/add.S). Clang assembles
the instructions with `-march=rv32i_zve32x -mabi=ilp32` and LLD links
[one.ld](src/test/resources/one/one.ld). The Scala loader copies the little-endian
ELF32 `PT_LOAD` segments into the Chisel scratchpad during reset and zeroes BSS.
All instruction execution and the pass/fail decision happen on the hart.

| Address | Contents |
| --- | --- |
| `0x80000000` | Reset PC and ELF entry |
| `0x80000400`, `0x80000410` | Left and right inputs |
| `0x80000420` | Reference words |
| `0x80000430` | Result words `00000001 80000000 fffffff9 00000000` |
| `0x80000440` | Signature, initially zero, then `1` on pass or `ffffffff` on mismatch |

The program checks the returned `vl`, issues two `vle32.v` instructions,
`vadd.vv` and `vse32.v`, then uses `lw` and `bne` to compare each word.
Both paths store the signature and stop at `ebreak`. The test runs fixed
and delayed memory and checks the exact retirement order and transfers.
A third run changes the last reference word and requires the failure signature.

### Reading the trace

Open `target/one/add.trace` after the example. PCs are hex byte offsets from
the reset PC. A dash in D, X, M or W means a bubble. The vector column shows
the handshake cycle for issue, then read, execute and writeback. `vl` is the
value before the clock edge. The last column shows the retiring PC and any
scalar write. For example, the delayed run holds the store at offset `040`
in decode throughout the add at `03c`.

```text
cycle   F   D   X   M   W  vector    mnemonic word      vl  stall/redirect  retire
   80 044 040 03c   -   -  issue     vadd.vv  021101d7   4  vector hold       -
   81 044 040 03c   -   -  read      vadd.vv  021101d7   4  vector hold       -
   82 044 040 03c   -   -  execute   vadd.vv  021101d7   4  vector hold       -
   83 044 040 03c   -   -  writeback vadd.vv  021101d7   4  vector hold     03c
```

The full trace also shows data addresses, blocked requests, waits and
responses. `RAW` means decode needs a register whose writer has yet to retire.
`drain` means older scalar work is finishing before vector issue.
The full suite also produces `target/one/hazards.trace` from
[hazards.S](src/test/resources/one/hazards.S). Look for the branch at `030`
held behind a load and the flush that discards the vector store at `034`.

## Tools

- **Build and RTL generation** require a JDK and sbt. The project pins sbt
  1.12.9, Scala 2.13.18 and Chisel 7.15.0. The JVM build uses repository-relative
  paths and the existing Chisel compiler plugin. The first build may download
  dependencies and firtool.
- **Simulation** uses ChiselSim with Verilator, make and a C++ toolchain.
  The standalone slice and vector unit tests need only these and the build tools.
- **ELF tests** also need Clang with RISC-V assembly support and the ELF linker
  `ld.lld`. Put the executables on PATH or set `CLANG` and `LD_LLD` to their
  executable paths. The JVM launches each process with an argument list.
  No C runtime, cross sysroot or instruction set simulator is needed.
- The exercised Linux setup used Temurin 25.0.2, Verilator 5.032 and LLVM
  21.1.8. Other host platforms have not been tested.

Generate and lint the standalone slice, hart and scratchpad system as needed.
Chisel writes separate module files, so the last two commands for lint use
the `synth` search path.

```sh
sbt 'runMain vectornyte.GenerateVectorNyteSlice'
verilator --lint-only synth/VectorNyteSlice.sv
sbt 'runMain vectornyte.GenerateVectorNyteOne'
verilator --lint-only --top-module VectorNyteOne -Isynth synth/VectorNyteOne.sv
sbt 'runMain vectornyte.GenerateVectorNyteOneSystem'
verilator --lint-only --top-module VectorNyteOneSystem -Isynth synth/VectorNyteOneSystem.sv
```

The ELF files, object files and traces in `target/one` and generated RTL in
`synth` are local build outputs. To inspect the example with LLVM, run
`llvm-objdump -d --mattr=+zve32x target/one/add.elf`.

## Execution contract

[VectorNyteOne](src/main/scala/vectornyte/VectorNyteOne.scala) fetches one
32-bit instruction per unstalled cycle. Decode reads the scalar register file
and waits for older writers through writeback. Execute resolves jumps and
branches, flushing both younger stages on a redirect. A pending scalar
memory access freezes the front of the pipeline while older writeback drains.
The scalar datapath handles RV32I integer register and immediate operations,
LUI, AUIPC, branches, JAL, JALR, and naturally aligned byte, halfword and
word loads and stores. A base FENCE needs no extra work on this serialized
data port. Only x0 has a guaranteed scalar reset value.

[VectorUnit](src/main/scala/vectornyte/VectorUnit.scala) has one context,
32 vector registers, VLEN 128 and four 32-bit lanes. A vector instruction
remains in scalar execute until it completes. No other instruction issues
or retires between its issue and completion.

| Stage | Action |
| --- | --- |
| Issue | After scalar M and W empty, `issue.fire` captures the instruction and scalar operand. |
| Read | Capture the vector sources, including vs3 for a store. Aliasing a destination with a source is safe. |
| Execute | Four parallel adds wrap modulo 2³² in one cycle. Memory operations stay here until the last response or first error. |
| Writeback | Hold the completion under backpressure. `retire.fire` commits successful register updates or reports a fault. |

Only unmasked `e32,m1,tu,mu` is supported. Reset clears vector registers
and `vl` and sets `vill`. `vsetivli` takes an immediate AVL. `vsetvli` takes
an unsigned scalar AVL, uses VLMAX when rs1 is x0 and rd is nonzero, and
keeps the current length when both are x0. Supported configurations set
`vl = min(AVL, 4)`. Unsupported vtypes set `vill` and clear `vl`. A supported
configuration restores operation. Data instructions while `vill` is set
report an illegal instruction. See the [RISC-V vector specification](https://github.com/riscvarchive/riscv-v-spec/blob/master/v-spec.adoc)
for instruction formats and AVL encoding.

The starter operations `vmv.v.x`, `vadd.vv`, `vslidedown.vi` and `vmv.x.s`
remain available. Inactive destination lanes retain their values.
`vmv.x.s` reads element zero even at `vl=0`. Slides read up to VLMAX and
supply zero for indices beyond the register. The original
[VectorNyteSlice](src/main/scala/vectornyte/VectorNyteSlice.scala) keeps its
coupled single-cycle issue/retire interface and original instruction set.

### Memory and stopping

- The hart has combinational `imem_addr` and `imem_rdata` and a shared
  ready/valid data port. Each accepted request uses an aligned word address,
  little-endian byte enables for stores and zero mask/data for reads. The
  target must return one response per request, including stores, no earlier
  than the following cycle. Hold payloads while blocked. Only one request
  can be outstanding.
- [VectorNyteOneSystem](src/main/scala/vectornyte/VectorNyteOneSystem.scala)
  maps 4 KiB at `0x80000000`. Write aligned host words during reset and
  inspect them after halt. The scratchpad retains other bytes across reset.
  Drive `allowRequest` high and `extraCycles` to zero for a one-cycle response.
  The delay is sampled at request acceptance. Out-of-range data requests
  return an error without writing. Unmapped fetch returns the illegal zero word.
- `vle32.v` and `vse32.v` access `base + 4*i` for `0 <= i < vl`, in increasing
  order. With zero length, neither alignment checks nor transfers occur.
  Active misaligned accesses fault before a request. A response error stops
  later lanes. Failed loads leave the whole destination intact. Successful
  store lanes remain visible and the failing lane must have no effect.
- `ebreak` retires and sets `status.halted`. An illegal instruction, misaligned
  taken target, or data fault halts with `status.fault` and squashes younger
  work. The faulting instruction does not retire. `stopPc` identifies the
  stopping instruction. On faults, `faultAddr` gives the bad target, effective
  data address or illegal instruction PC. Reset starts a new run.

There is no trap handler, interrupt support, restart or `vstart`, CSR access,
ECALL service, compressed fetch, FENCE.I, cache coherence, masking, other
vector type, indexed/strided memory, chaining or vector overlap. Directed
simulation and generated RTL lint provide no formal, synthesis or timing
guarantee.

## Public scalar reuse

[build.sbt](build.sbt) compiles selected KryptoNyte sources directly from
[rtl/library](../../rtl/library/src/main/scala) with their existing authorship
and license notices. These are `RV32IDecode`, `ALU32`, `RegFile2R1WMem` with
`RegFileMTMem`, `LoadUnit` and `StoreUnit`. The fetch interface and reset PC
follow [ZeroNyte RV32I](../../rtl/ZeroNyte/rv32i/src/main/scala/ZeroNyteRV32ICore.scala).
The independent RTL build and pinned textbook release are unchanged.
