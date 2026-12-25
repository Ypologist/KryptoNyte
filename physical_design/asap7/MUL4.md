# Four local product pipes for D7

A faster multiplier can take more cycles between dependent instructions.
This experiment keeps [D7](https://github.com/Ypologist/KryptoNyte/commit/cf96c53c486a8f6eac3fd42c0d21c43dc986346a)
and its [shared multiplier](D7MUL.md) as controls. The shared design is
[0e41e26](https://github.com/Ypologist/KryptoNyte/commit/0e41e263f96332c09a7616fe18cadf9d76f53c4f).
All designs retain four issue banks, 32 ROB slots, 64 physical names, a
single ordered data service, the same predictor and the original retirement
snapshot. Only the product designs implement Zmmul. Neither has division.

## What changes at the registers

```text
shared    oldest in bank -> global winner -> chosen operands | EX1 | EX2 | WB
local     oldest allowed -> local RR with WB bypass | M1 | M2 | M3 | M4 | WB
                                             ALU  | X1 | X2 | WB
```

[93bc9a4](https://github.com/Ypologist/KryptoNyte/commit/93bc9a488514c5aae7e4e319dbd4a3c59fd9f7f0)
adds `DeepWindow.mul4` to [GenerateDeep.scala](../../rtl/DeepNyte/rv32i/src/main/scala/scabook/riscv/GenerateDeep.scala).
[The scheduler](../../rtl/SpecuNyte/rv32i/src/main/scala/scabook/riscv/RiscvSpeculative.scala)
selects only within a bank. A granted product reserves that bank's only WB
port. An ordinary two-stage operation granted two clocks later would collide.
`productRows` filters that grant to products, so an eligible later product can
still issue. A skipped entry remains pending.

For a product granted at edge 0, the dependent grant can occur at 5.
The ordinary ALU dependence remains four clocks. The register-read
multiplexer compares physical tags against all four valid product results.

| Relative edge | Product and dependent consumer |
|---:|---|
| 0 | Grant producer and save its schedule tag |
| 1 | Capture operands, operation and destination together |
| 2 | M1 result captured. Protect the future local completion port |
| 3 | M2 result captured. Early wakeup can qualify a dependent operand |
| 4 | M3 result captured. Sample eligible entries for the next grant |
| 5 | M4 result enters registered WB. Grant dependent if it wins its bank |
| 6 | Dependent captures that result by bypass, concurrent with the PRF write |

`Seq.iterate(x, 4)` contains the original tag and three delayed tags.
The normal WB register supplies the fourth boundary. `laneWake` promises
the product one cycle before `announce`, which remains the ordinary
port-validity check. Cleanup invalidates each outstanding stage and the
reservation. The PRF can contain speculative results. The committed
map, exception metadata and store effects change only in program order.
A killed product cannot wake an instruction that later reuses its name.

## Change the critical path, then measure again

[LaneMultiplier.scala](../../rtl/DeepNyte/rv32i/src/main/scala/scabook/riscv/LaneMultiplier.scala)
forms 32 unsigned partial products. For signed high halves subtract the
other unsigned operand shifted by 32 for each signed negative input.
Two complemented high words plus the constant two in that word implement
both corrections modulo 2⁶⁴. Group triples of rows into sums and shifted
carries. Each stage below ends at an existing register. The design does
not put an extra register on the result selected for WB.

| Revision | M1 | M2 | M3 | M4 to result | R2R | All | Cell µm² | Flops |
|---|---:|---:|---:|---:|---:|---:|---:|---:|
| [A](https://github.com/Ypologist/KryptoNyte/commit/aa6699964959ac08c24865fa37fe0a84922ba4a1) | 366.03 | 273.65 | 261.67 | 900.02 | 900.0241 | 900.0241 | 23,855.11 | 27,357 |
| [B](https://github.com/Ypologist/KryptoNyte/commit/eb386c07a3a8d9c5cbc10506317e0a84e5b0fec9) | 366.03 | 273.89 | 261.67 | 649.38 | 658.3029 | 680.3003 | 23,940.37 | 27,357 |
| [C](https://github.com/Ypologist/KryptoNyte/commit/8d75c9e857ff87a212ec56375bb57b72e2e22210) | 433.27 | 336.38 | 407.26 | 391.59 | 658.3029 | 680.3003 | 23,667.83 | 26,393 |

Path delays in ps include clock-to-Q and setup. A uses 2/3/3 reduction
levels. Removing arbitration and cutting the compression tree left the
final 64-bit add plus selection at 50.1464 + 831.1727 + 18.7051 ps.
B computes the sum for carry 0 and 1 in each byte and resolves the byte
carries in parallel. Its critical path moves out of the multiplier.
C moves reduction to 3/4/1 levels and registers both byte sums and
propagation at the end of M3. C saves 964 flops at the same period.
Its localized M4 path starts at `value_data_unit_2.chunks0_1[8]` and
ends at `results_2_data[24]`. The entire result family reaches 499.8269 ps
from an ordinary ALU partial, including trap-value selection.

C has 241,207 mapped cells. The 16-level `read_u_a[1]` to `a_16[30]`
operand path takes 45.1719 + 592.5596 + 20.5713 = 658.3029 ps after
rounding. Two buffers consume 165.60 ps. Completion write takes 643.91 ps.
The primary reciprocal is 1,519.06 MHz. `pending_0[7]` to the external
`events_pending[4]` limits the interface to 680.3003 ps or 1,469.94 MHz.
Only the internal estimate clears the 666.667 ps target. The [same flow](README.md)
uses flattened Yosys/ABC and OpenSTA, ASAP7 RVT TT at 0.70 V and 25 °C,
2 fF, 50 ps input transitions, zero I/O delay and a 1,000 ps ideal clock.
All paths remain constrained. No placement, extraction or closure is implied.

## Distinguish acceptance rate, latency and elapsed time

| 4,096-product diagnostic unless indicated | Shared cycles | Local cycles | Shared µs | Local µs |
|---|---:|---:|---:|---:|
| Independent MUL or rotating high halves | 4,115 | 2,067 | 6.161 | 1.361 |
| Repeated MUL on one accumulator | 16,399 | 20,496 | 24.551 | 13.493 |
| Alternating MUL/ADD, 2,048 products | 16,399 | 18,447 | 24.551 | 12.144 |
| Four taps, chained reduction | 5,465 | 5,402 | 8.182 | 3.556 |
| Four independent output accumulators | 4,378 | 3,605 | 6.554 | 2.373 |

Cycles include setup and exit. A standalone four-unit test accepts
1,024 consecutive groups of four. In the complete processor four MULs
issue together for up to six consecutive clocks. The 4,096 independent
grants span 2,046 clocks, versus 4,096 on the shared design. When the
window fills, D7 can drain a full row only every second edge. The
recurrence has 4,095 measured grant gaps, all five clocks locally and
four with the shared unit. The two arithmetic-only FIR schedules each
check 1,024 results and retire 7,168 kernel instructions.

The compiled FIR also loads and stores. Its O1 kernel changes from
450,738 instructions in 483,248 clocks (0.933 IPC, 317.271 µs) to
9,999 in 25,515 (0.392, 38.198 µs) with one unit and the same 9,999 in
24,874 (0.402, 16.375 µs) with four. At O3 the Zmmul kernel takes
24,617 vs 24,618 clocks. All 1,024 output words match. Keep the
separate archived DSP image out of these comparisons. It takes
1,905 and 1,973 cycles on the two product designs and stores 1,809.

| 21 programs | Retired | Cycles | I/C | C/I | GM IPC | Est. ms | All-path ms |
|---|---:|---:|---:|---:|---:|---:|---:|
| O1 RV32I | 236,795,772 | 495,868,669 | .478 | 2.094 | .455 | 325.557 | 325.607 |
| O1 shared | 142,629,652 | 322,839,739 | .442 | 2.263 | .441 | 483.321 | 483.321 |
| O1 local | 142,629,652 | 324,037,354 | .440 | 2.272 | .438 | 213.315 | 220.443 |
| O3 RV32I | 232,590,208 | 487,977,801 | .477 | 2.098 | .453 | 320.377 | 320.426 |
| O3 shared | 138,557,601 | 318,743,944 | .435 | 2.300 | .426 | 477.189 | 477.189 |
| O3 local | 138,557,601 | 319,957,792 | .433 | 2.309 | .423 | 210.629 | 217.667 |

At each optimization level 10 programs tie the shared cycle count and
11 take more cycles. Every estimated gain over the shared machine depends
on clock improvement. Against RV32I, 11 of 21 programs at O1 and 12 at
O3 finish sooner. Using all paths reduces both counts to nine. Aggregate
speedups over software are 1.526× and 1.521×. Area increases 15.07% over
shared and 19.67% over RV32I. Replication, arithmetic, bypass and latency
change together. Isolating replication alone would require a timing-matched
one-unit control with the same arithmetic and scheduling policy.

## Validation and limits

[The entry points](../../tests/sim/issue_study/d7mul/README.md) cover
three Scala cases, Verilator lint, the same 40 RV32I and four product
architectural ELFs versus Spike with immediate and variable waits, and
eight directed ELF runs on A, B and C. The first rollback test underfilled
the pipeline. The revised dependency places an actual product in flight
at the older correction. [c9488ea](https://github.com/Ypologist/KryptoNyte/commit/c9488ea5469f5752d6294b95fa6b102c9da3268c)
adds 128 products with distinct results rotating within each bank on
consecutive grants. It also restores the exact generated control names.
The generated control RTL and C match their original timed inputs byte
for byte. A and B ran seven pilot streams and all six diagnostics. C ran
all 45 product images including those pilots. All 281,187,253 ordered
records from the 42 paired Zmmul programs match the shared design.
These checks cover the stated execution environment and ISA subset.
