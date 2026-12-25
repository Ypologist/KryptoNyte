# SimulNyte results

All 94 RTL launches passed. Each of the 202 hart runs produced the
expected output and matched the original D7 retirement digest.
The simulator checked 1,856,676,733 retirements across those launches.
The [replay recipe](README.md) separates measured cycles from mapped
performance estimates. The fixed-work suite below has a different
denominator from that validation total.

## What changed

Baseline [D7](https://github.com/Ypologist/KryptoNyte/tree/cf96c53c486a8f6eac3fd42c0d21c43dc986346a)
selects its own four banks and retires one prepared prefix.
[SimulNyte](https://github.com/Ypologist/KryptoNyte/tree/ac8ed3cf21798bf77bdd26d6871f969902bec94a/rtl/SimulNyte/rv32i)
retains that pipeline through the twelfth boundary and commits in order
per hart. This is a throughput experiment with more private state.
It keeps the execution width and unit count fixed.

~~~text
D7       local bank -> RR and private operands -> EX1 -> EX2 -> local completion
SMT      n nominees -> grant per bank -> RR owner mux -> EX1 -> EX2 -> tagged completion
D7       one head prefix -> ordered memory and commit
SMT      n head prefixes -> one grant, held through waits -> owner only
~~~

[SharedWindowPort and RiscvSpeculative](https://github.com/Ypologist/KryptoNyte/blob/ac8ed3cf21798bf77bdd26d6871f969902bec94a/rtl/SpecuNyte/rv32i/src/main/scala/scabook/riscv/RiscvSpeculative.scala)
qualify fetch, issue, prefix acceptance and predictor training. Only
the winning bank removes its pending entry. The original unshared path
still elaborates byte for byte. [RiscvSimul.arbitrate and SimulLane](https://github.com/Ypologist/KryptoNyte/blob/ac8ed3cf21798bf77bdd26d6871f969902bec94a/rtl/SimulNyte/rv32i/src/main/scala/scabook/riscv/RiscvSimul.scala)
rotate priority independently and select operands at register read.
The original valid, owner-local tag and cleanup logic qualify result
capture. No added pipeline stage hides arbitration latency. Expect
extra delay from the shared operand and retirement selects. Compare
the actual capture groups below.

## Measured work and estimated duration

Four copies of each of the 22 RV32I images give 88 jobs and 947,209,132
retired instructions at every hart count. Repeat the observed homogeneous
batch duration 4/n times per image. Speedup is relative to the one-hart
SimulNyte. The frequency for each row is its own mapped ASAP7 RVT TT
register-to-register estimate. Area includes private flop arrays.

| Harts | Cycles for equal work | Aggregate IPC | R2R MHz | Time ms | Speedup | MIPS | Cell µm² |
|---:|---:|---:|---:|---:|---:|---:|---:|
| 1 | 1,983,511,092 | 0.47754 | 1438.13 | 1379.225 | 1.000 | 686.77 | 19619.36 |
| 2 | 1,012,722,208 | 0.93531 | 1223.78 | 827.539 | 1.667 | 1144.61 | 38161.94 |
| 4 | 627,821,193 | 1.50872 | 1096.56 | 572.536 | 2.409 | 1654.41 | 74878.94 |

A single pass with one hart takes 495,877,773 cycles, exactly D7's
count on every image. The wrapper has different control, monitoring
ports and mapped logic. Its own estimated single-pass time is 344.806 ms,
compared with 325.56 ms for D7. Reusing D7's clock would obscure this cost.
The four-hart core supplies 2.41 times the aggregate throughput for
3.82 times the cell area. Throughput per mm² falls from 35,005 to
22,094 MIPS. The worst individual service time is 2.204 times solo on
statemate. Equal progress among copies does not guarantee low latency.

| Harts | Issued slots | Mixed cycles | Contested cycles | Fetch lost | Commit lost | ROB full | Longest gap |
|---:|---:|---:|---:|---:|---:|---:|---:|
| 1 | 21.33% | 0 | 0 | 0 | 0 | 23.91% | 13 |
| 2 | 39.47% | 3.28% | 27.00% | 13.15% | 0.14% | 16.53% | 14 |
| 4 | 53.47% | 3.20% | 39.72% | 50.81% | 21.57% | 9.38% | 20 |

The first three ratios use shared slots or batch cycles. The next
three use summed active hart cycles. They may overlap. Gap counts
consecutive active cycles without a retirement on one hart. On the
four-copy software DSP job, only 3 of 12,382 cycles mixed harts.
Similar instruction streams can take turns using whole banks of ready
work. Independent progress can fill empty issue cycles as well as
empty slots on a given edge. The [directed trace](../../../rtl/SimulNyte/rv32i/README.md#read-one-isolation-trace)
shows both owners on a single edge.

## Different jobs in the same window

Each ordered [list of four jobs](../../../tests/sim/issue_study/simul.py)
runs once per machine. The first three columns give estimated serial
batch totals in ms. The other columns describe the four-hart launch.
Slowdown compares active time with the same image on SimulNyte 1.
The shortest job may finish well before the longest and leave capacity idle.

| List | 1 hart | 2 harts | 4 harts | Speedup | Mixed cycles | Jain | Worst slowdown |
|---|---:|---:|---:|---:|---:|---:|---:|
| Compute | 29.921 | 19.358 | 15.770 | 1.897 | 36.79% | 0.9902 | 1.812 |
| Control | 18.680 | 13.451 | 9.498 | 1.967 | 20.08% | 0.9958 | 1.691 |
| Data | 21.285 | 15.614 | 10.481 | 2.031 | 28.39% | 0.9960 | 1.754 |
| Varied | 21.568 | 20.521 | 14.554 | 1.482 | 14.32% | 0.9970 | 1.542 |

## Where the timing goes

The matched [mapping method](../README.md) uses the same ideal 1,000 ps
test point throughout. All mapped area and timing values below are
pre-layout. Each family entry is the maximum register path ending in
that family, in ps including clock-to-Q and setup. Several paths cross
the same decision. Adding a column would count unrelated paths together.

| Harts | Flops | Cells | Issue grant | Operands | Commit state | Trap | Write | All paths ps | All MHz |
|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| 1 | 22,945 | 207,263 | 584.12 | 629.75 | 640.64 | 604.59 | 695.35 | 772.1172 | 1295.14 |
| 2 | 43,948 | 406,373 | 576.02 | 544.92 | 782.81 | 817.14 | 813.52 | 916.5400 | 1091.06 |
| 4 | 85,940 | 799,078 | 653.44 | 534.68 | 859.39 | 873.50 | 911.94 | 1009.7224 | 990.37 |

The limiting register paths move from a buffered cause bit to load
writeback on one hart, to the trap value on two, and back to load
writeback on four. With four, a head-discard bit on h2 changes the
grant to h3. That grant changes the value on h3’s load writeback input.
The path takes 44.3579 ps in clock-to-Q, 848.7705 ps in 24 combinational
cells including 205.4118 ps of buffering, and 18.8135 ps of setup.
Maximum reported cell fanout is ten. The all-path maximum ends at
retire data bit 16 and misses the common test point by 9.7224 ps.
Using the all-path clocks gives 1531.503, 928.200 and 633.925 ms for
the equal-work suite. No placement or routed closure is implied.
A future experiment could register the retirement grant or stage a
local candidate result. It would need to preserve a locked memory
operation, recheck live state and charge any new bubbles.

## Two activity examples

| Harts | DSP cycles | DSP mW | DSP nJ/job | Dhrystone cycles | Dhrystone mW | Dhrystone nJ/job |
|---:|---:|---:|---:|---:|---:|---:|
| 1 | 9,104 | 15.792 | 287.55 | 37,830 | 14.719 | 1113.63 |
| 2 | 9,919 | 29.564 | 293.24 | 37,936 | 28.079 | 1065.22 |
| 4 | 12,382 | 55.769 | 345.27 | 50,010 | 53.825 | 1345.89 |

All six gate replays matched every RTL output on every measured cycle.
A second run reproduced each activity file, batch record and reported
power total. A common 2 ns clock applies only to this supplemental
[activity model](README.md#what-the-power-calculation-includes).
Energy per job rises on the DSP kernel, while the Dhrystone estimate
dips at two harts. Glitches, clock distribution, wires and external
memories are absent. Two jobs cannot establish suite energy efficiency.
