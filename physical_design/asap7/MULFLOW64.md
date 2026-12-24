# What does a sixteen-row instruction window buy?

The controlled change starts with [Flow](MULFLOW.md) and leaves
[Pair](MULADD.md) off. The larger window exposes enough independent
work to change the FIR schedules. A second comparison therefore
repeats exactly the original adjacent MUL and ADD rule on the larger
machine. Keep all four configurations.

## Engineering change record

The 32-slot controls are
[Flow](https://github.com/Ypologist/KryptoNyte/commit/deeb75f61ec8db505ceea753d5824cdb5fef6896)
and [Pair](https://github.com/Ypologist/KryptoNyte/commit/1676f2068d4efa0cde1cefa984ec77d9230ff1fb).
The [generator](../../rtl/DeepNyte/rv32i/src/main/scala/scabook/riscv/GenerateDeep.scala)
exposes the following settings.

```scala
val flow64 = mulflow.copy(entries = 64)  // ddcd9fa
val pair64 = muladd.copy(entries = 64)  // 41aa1b4
```

[ddcd9fa](https://github.com/Ypologist/KryptoNyte/commit/ddcd9fa7aa092284dadc3e30db64a954a96c0886)
changes the unpaired control alone.
[41aa1b4](https://github.com/Ypologist/KryptoNyte/commit/41aa1b41b73e3e88a51073b085c0956ce1e4f139)
enables the paired control separately. The case class `Window` in
[RiscvSpeculative.scala](../../rtl/SpecuNyte/rv32i/src/main/scala/scabook/riscv/RiscvSpeculative.scala)
derives all dependent sizes. No stage boundary moved.

| Resource | Flow or Pair | Flow64 or Pair64 |
|---|---:|---:|
| Four-position ROB rows | 8 | 16 |
| Issue entries in each of four banks | 8 | 16 |
| Row index / slot index bits | 3 / 5 | 4 / 6 |
| Physical names / tag bits | 80 / 7 | 112 / 7 |
| Integer lanes / four-stage product units | 4 / 4 | 4 / 4 |
| Maximum ordered external data operations per cycle | 1 | 1 |

Each packet consumes a row even with inactive lanes. The ROB, pending
masks, issue banks, completion and memory-order state share positions.
`Scheduled.precedingStore` uses the larger slot index. Physical names
count 32 architectural names, one per potential resident writer and
16 transient names for the registered exchange. This scales the
resident window as a system. It does not distinguish a larger ROB
in isolation from an independently sized issue queue or register file.

```text
              pending & sampled wakeup          WB bypass
                            |                       |
 8 or 16 rows per bank -> ready -> oldest -> operand read -> X1 -> X2 -> WB
                            ^                       |
                     WB reservation                 +-> M1 -> M2 -> M3 -> M4/WB
             commit <- ordered head <- completion indexed by bank/row
```

In both designs `promised` permits a guaranteed full-row exchange.
`blockedRob` counts a waiting dispatch denied a row. It is a Boolean
per clock. A filled ROB may have no packet waiting or may be about
to exchange a row. Physical starvation is a distinct `blockedPrf`.
Reservation of a lane's writeback port can limit eligible work
before the oldest ready bit wins. An empty neighboring bank can
also accept a linked ADD in the paired variant.

## Correctness and measurement

Run the [lab commands](../../tests/sim/issue_study/d7mul/README.md#compare-eight-and-sixteen-resident-rows)
from this revision. The entry points are `bash tests/sim/check_window.sh flow64`
and `bash tests/sim/check_window.sh pair64`. Each passed four sbt tests,
Verilator lint, 44 architectural ELFs against Spike, all 44 again
with memory waits, and four additional ELFs each at delays 0 and 6.
The exact benchmark simulators also reproduced all 96 signatures and
retirement traces per core and the directed execution logs. These
checks cover the tested RV32I and Zmmul cases.

[Flow64CapacitySpec](../../rtl/DeepNyte/rv32i/src/test/scala/scabook/riscv/Flow64CapacitySpec.scala)
holds a load and 63 dependent destinations live, fills all 16 rows,
checks for zero physical stalls, then verifies 128 ordered results.
The next fetch faults at 0x80000200. Check cause 1, PC and address,
one load handshake and no younger store. The first test draft at
[0db91cc](https://github.com/Ypologist/KryptoNyte/commit/0db91cce5566e121d8d3c17a6fa0d2bebf2d03f0)
missed the release-edge retirement.
[5a1b197](https://github.com/Ypologist/KryptoNyte/commit/5a1b19780fb31c67d67dc67eedb1e6c5d525cb48)
starts logging before asserting ready. The RTL did not change.

## Latency, sustained rate and useful work

With only eight rows, the first products occupy the window until
the oldest group retires. At clock 19 the first replacement row
enters. At 20 it has yet to pass sampled readiness. This leaves
two idle grant clocks per internal batch boundary. Counts below include
only PCs in the independent product loop.

```text
clock             11 12 13 14 15 16 17 18 19 20 21 22
Flow grants        4  4  4  4  4  4  4  4  0  0  4  4
Flow64 grants      4  4  4  4  4  4  4  4  4  4  4  4
Flow64 retires     0  0  0  0  0  0  0  0  4  4  4  4
```

All four lanes accept a product on every clock from 11 through
1034 on Flow64. Retirement spans clocks 19 through 1042. The full
4103-instruction program takes 1047 clocks instead of 1301.
The separate register-only high and low forms sustain the same
rate. A true recurrence still needs five clocks to the next grant.

| Kernel retirement span | Flow cycles | Flow64 cycles | Flow IPC | Flow64 IPC | Flow µs | Flow64 µs |
|---|---:|---:|---:|---:|---:|---:|
| 4096 independent MUL | 1278 | 1024 | 3.205 | 4.000 | 0.864 | 0.779 |
| 4096 mixed product forms | 1278 | 1024 | 3.205 | 4.000 | 0.864 | 0.779 |
| 4096 dependent MUL | 20476 | 20476 | 0.200 | 0.200 | 13.845 | 15.569 |
| 2048 alternating MUL and ADD | 18427 | 18427 | 0.222 | 0.222 | 12.459 | 14.011 |
| Interleaved outputs | 3071 | 2053 | 2.334 | 3.491 | 2.076 | 1.561 |
| Sliding window | 4388 | 2575 | 1.634 | 2.784 | 2.967 | 1.958 |
| Compiled O1 | 24619 | 24619 | 0.406 | 0.406 | 16.646 | 18.719 |
| Compiled O3 | 24364 | 24364 | 0.405 | 0.405 | 16.474 | 18.525 |

All four FIR kernels check 1024 outputs. On interleaved Flow64
there are 2029 clocks with all rows occupied. Only 255 block
dispatch, down from 1276. For sliding, clocks with at least four
eligible entries rise from 576 to 1519, but four issue on only
856 of the latter. In compiled O1 the pending peak rises from 27
to 55 while clocks outside cleanup with no eligible work fall
from 18320 to 18312. Both acknowledge 2436 transfers at the ordered
head with zero external waits. No focused trace stalls for names.
Capacity cannot supply an earlier load result here.

The compiled measurements include memory. The hand filters isolate
arithmetic. With 4096 multiplies and 3072 adds interleaved, Flow64
completes 1.995 products and 0.499 outputs per retirement clock.
Restricting the denominator to the 2044-clock multiply grant span
gives 2.004 initiated products per clock. The profiler counts all
traffic in the retirement interval, including speculative grants.
Its independent run sees 1016 four-grant clocks during the kernel
retirement interval because eight full groups have already issued.

Pair64 links 2047 of 2048 dependent opportunities. The chain drops
to 10240 clocks (8.928 µs). The hand filters have no adjacent
eligible pairs. Compiled O1 links 130 ADDs, saving eight clocks
(21.458 µs). O3 links three, saving twelve (21.232 µs). These
results concern a specific adjacency rule at each window size.
Four fully utilized MAC units could perform eight arithmetic
operations per clock. This implementation has four architectural
positions and needs two per linked pair, including both destination
writes and retirements. Eight ISA instructions per clock would
require additional front-end, rename, execution and retirement bandwidth.

## Physical cost

The same ideal 1000 ps clock, zero port delays, 50 ps input slew,
2 fF outputs and flop-based arrays use ASAP7 RVT TT at 0.70 V and
25 C. Use register-to-register setup for the main estimate. All-path
limits include observation ports. Areas sum mapped cell footprints.
These numbers have no placement, extracted wires or clock tree.

| Design | Cells | Flops | µm² | Final product ps | Grant ps | Reserve ps | R2R ps | All ps |
|---|---:|---:|---:|---:|---:|---:|---:|---:|
| Flow | 261787 | 27455 | 25339.18 | 391.84 | 676.15 | 600.33 | 676.1512 | 680.6860 |
| Flow64 | 411595 | 42125 | 38770.09 | 391.82 | 760.35 | 689.47 | 760.3494 | 858.1743 |
| Pair | 271960 | 28121 | 26134.29 | 419.09 | 747.55 | 777.92 | 777.9237 | 777.9237 |
| Pair64 | 434484 | 43055 | 40426.78 | 419.05 | 866.10 | 871.88 | 871.8794 | 885.6947 |

Flow64's `pending_3[4]` to `read_3_u_decoded_op_dec_imm[0]` takes
56.1335 ps clock-to-Q, 697.1192 ps logic and 7.0968 ps setup
(rounding applies). Four of 16 levels are buffers costing 228.69 ps.
Pair64's `pending_0[3]` to `reserved_REG_1` takes
50.7423 + 800.4886 + 20.6486 ps. Four buffers cost 299.51 ps
over 17 levels. The corresponding all-path limits end at
`events_pending[5]` and `io_issued[2]`. Requiring every output in
the period changes the independent comparison to 0.870 µs for Flow
and 0.879 µs for Flow64. This reversal is why both boundaries matter.
The separate final product probe originally missed Pair's generated
`lowOrHigh_unit` prefix. `window_paths.py` checks all four instances
in each design without changing the whole-core path search or SDC.
