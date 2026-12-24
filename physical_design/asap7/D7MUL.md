# Sharing one pipelined multiplier in DeepNyte

## Hardware change

Starting at [D7 cf96c53](https://github.com/Ypologist/KryptoNyte/commit/cf96c53c486a8f6eac3fd42c0d21c43dc986346a),
[1921f3d](https://github.com/Ypologist/KryptoNyte/commit/1921f3d848baa3fa523e8b63c63e1f4be7dacebc)
adds `GenerateDeep d7mul`. The existing `drain` elaboration retains the
same synthesis inputs. Both use a four-wide, 32-entry RV32I D7 with 64
integer physical registers, a bank per lane, retirement-time correction,
one retirement memory service and registered head snapshots.

```text
drain    bank grant -> PRF read -> integer EX1 | EX2 -> tagged WB -> done -> head
d7mul    bank grant -> PRF read -> integer EX1 | EX2 -> tagged WB -> done -> head
          gate MUL       |          Booth/CSA  | add      ^
          per bank       +-- one-hot operands -+----------+
```

* In [RiscvSpeculative.scala](../../rtl/SpecuNyte/rv32i/src/main/scala/scabook/riscv/RiscvSpeculative.scala),
  `Window.multiply` defaults to absent. `isProduct` checks OP, funct7=1
  and funct3=0 through 3. Decode retains a fetch error and relaxes only
  the four legal products. DIV and REM remain illegal.
* Each bank nominates its oldest ready instruction. A rotating one-hot
  grant among product nominees enables at most one such operation.
  Denied products stay pending and do not wake consumers. Other banks
  can run ordinary operations. A bank cannot skip its losing nominee.
* [GenerateDeep.scala](../../rtl/DeepNyte/rv32i/src/main/scala/scabook/riscv/GenerateDeep.scala)
  plugs in the pinned public [PipelinedMultiplier](../../textbook/rv32i/src/main/scala/scabook/multipliers/PipelinedMultiplier.scala).
  `mulPorts` and `mulArgs` select one pair of operands and its existing
  ALU operation at register read. `product_chosen` holds them at the
  execute input. Seventeen radix-4 Booth partials reduce to registered
  carry/save vectors in EX1. EX2 adds and selects the requested half.
  MUL takes the low word. MULH, MULHSU and MULHU use signed/signed,
  signed/unsigned and unsigned/unsigned high halves.
* The EX2 mux drives `value.data` before the existing per-bank writeback
  and completion path. The lane valid, destination, ROB location and
  exception state follow the ordinary pipe. The product has no independent
  write enable. A kill can leave bits in arithmetic registers without
  publishing data, freeing a tag or completing a replacement row.
  The existing command-to-dependent-grant interval is four clocks.
  One grant each cycle is an initiation rate, distinct from that latency.

## Verification

[The gate and directed tests](https://github.com/Ypologist/KryptoNyte/commit/f0f521fd7a499088e80ad8978297a45f5fc132e2)
exercise signs, x0, RAW, WAW, tag reuse, delayed and faulting loads,
branch squash with a product in flight, precise DIV rejection and
256 consecutive rotating product grants across ROB wraps. The maximum
grant rate here is one product per cycle. [Reproduction instructions](../../tests/sim/issue_study/d7mul/README.md)
cover the actual sbt/Verilator gate, workloads and matched mapper.

The first elaboration needed an explicit arbiter priority width. The
first architecture gate selected only the 40 RV32I tests. The independent
count check failed, exposing that the issue-core suite builder had skipped
the M directory. The corrected gate selects exactly four additional
legacy product programs. RISCOF uses M metadata for selection. Spike
executes the same ELFs under RV32I_Zmmul. All 44 signatures and retirement
traces matched with zero waits and again with variable waits up to six.
The two Scala suites, lint and four directed ELFs in both modes also
passed. The scope is these tests and memory model.

## Mapped stage budgets

The [same flow](README.md) uses Yosys/ABC and OpenSTA, flattened,
flop-based state, ASAP7 RVT TT at 0.70 V and 25 °C, 1,000 ps ideal clock,
50 ps input transition, zero I/O delay and 2 fF output loads. Each
register path includes clock-to-Q and setup. These estimates exclude
placement, clock-tree and routed interconnect.

| Quantity | D7 | D7 with one product lane |
|---|---:|---:|
| Mapped cells | 209,873 | 218,311 |
| Flops | 22,917 | 23,117 |
| Cell area (µm²) | 19,778.339 | 20,568.764 |
| Longest register path (ps) | 656.5394 | 1,497.0916 |
| Reciprocal (MHz) | 1,522.904 | 667.962 |
| Overall limit (ps) | 656.6404 | 1,497.0916 |
| Input to register (ps) | 562.9098 | 561.4579 |
| Register to output (ps) | 656.6404 | 1,047.6251 |
| Input to output (ps) | 428.9792 | 495.7811 |

| Shared design path | C-Q (ps) | Logic (ps) | Setup (ps) | Total (ps) |
|---|---:|---:|---:|---:|
| `pending_1[3]` → `winner_priority[3]` | 45.1719 | 848.1879 | 6.3488 | 899.7086 |
| `pending_1[3]` → `reading_3` | 45.1719 | 950.9137 | 19.0975 | 1,015.1831 |
| `pending_1[3]` → `pending_3[2]` | 45.1719 | 993.2578 | 8.4769 | 1,046.9066 |
| `product_chosen[38]` → `product_unit.regSum[63]` | 64.3038 | 1,414.3730 | 18.4148 | 1,497.0916 |

In D7 the longest register path ran from `pending_1[2]` to
`read_1_u_decoded_op_pc[0]`. Here the critical path begins **after**
operand selection. The Booth and compression work occupies 40 levels
with peak fanout 10 and one buffer taking 93.6030 ps. The separate
26-level cross-bank pending update contains 298.6356 ps in buffers.
Replication alone would leave the arithmetic path. Splitting only the
arithmetic could expose arbitration. The design misses even the 1,000 ps
constraint. It must save more than 2.28× in cycles to reduce elapsed
time against D7 at these mapped periods.

## FIR first

[83b2e5b](https://github.com/Ypologist/KryptoNyte/commit/83b2e5b6d07a046ec119107aa1a36e8b799af5a8)
builds the same eight-output unroll with runtime taps twice. Each kernel
produces 1,024 independently checked outputs. Time in µs equals simulated
cycles times the corresponding register period in ps divided by 10⁶.

| Scope | ISA | Retired | Cycles | IPC | Estimated µs |
|---|---|---:|---:|---:|---:|
| O1 kernel | RV32I | 450,738 | 483,248 | 0.933 | 317.271 |
| O1 kernel | RV32I_Zmmul | 9,999 | 25,515 | 0.392 | 38.198 |
| O3 kernel | RV32I | 450,097 | 476,466 | 0.945 | 312.819 |
| O3 kernel | RV32I_Zmmul | 9,871 | 24,617 | 0.401 | 36.854 |
| O1 complete | RV32I | 473,314 | 521,660 | 0.907 | 342.490 |
| O1 complete | RV32I_Zmmul | 32,575 | 63,927 | 0.510 | 95.705 |
| O3 complete | RV32I | 472,673 | 514,878 | 0.918 | 338.038 |
| O3 complete | RV32I_Zmmul | 32,447 | 63,029 | 0.515 | 94.360 |

Both kernel pairs replace 428,032 dynamic `__mulsi3` instructions
(including 139,264 conditional branches) with 4,096 MULs. Other code
changes too. Despite lower IPC, the O1 kernel finishes an estimated
8.31× faster. Including initialization and validation narrows the gain
to 3.58×. The same expected results and each ISA's own Spike trace
were checked independently.

The separate archived DSP images have signature 1809 and run in
9,104 and 1,905 cycles respectively. They retire 6,511 and 804
instructions, with 5,706 helper instructions versus 68 products.
These historical programs lack a verified common build. They are
excluded from the controlled recompilation study.
