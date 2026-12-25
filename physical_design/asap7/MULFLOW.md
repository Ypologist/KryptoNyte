# Can the processor consume four products per cycle?

[Local C](MUL4.md) at [dad79a2](https://github.com/Ypologist/KryptoNyte/commit/dad79a2cf40d6016fb231e53b50076b73aedca2d)
has four pipelined multipliers. They can each accept new inputs every
clock. A separate question is how fast the entire machine releases
resources for the next group.

## Change record

[18fc07b](https://github.com/Ypologist/KryptoNyte/commit/18fc07bf748a0cea30a7b84bbb90f827916fb87a)
ports [the sustained RV32I exchange](https://github.com/Ypologist/KryptoNyte/commit/26d9f79c87e7ebcb40d4be4e0e485c8dde175a47)
to `DeepWindow.mulflow`. In
[RiscvSpeculative.scala](../../rtl/SpecuNyte/rv32i/src/main/scala/scabook/riscv/RiscvSpeculative.scala)
`Window.turnover` controls `sampleRow`, `promised`, the consumed mask
and the full-window test. The 32 slots, four banks, predictor, ordered
memory service and all product datapaths stay fixed. Physical names
increase from 64 to 80 to accommodate pending allocations and delayed
releases. This is a comparison of the complete retirement repair.

```text
clock             t             t+1               t+2
local C           pop A         discard old A     pop B
snapshot read     A             B                 B

flow              pop A         pop B             pop C
snapshot read     B             C                 D
```

A row of ordinary, complete live entries can promise a pop one cycle
ahead. Only a promised exchange can replace a full row. Capture the
successor while committing the head. On a partial replay clear the
consumed lanes only from the same row. A waiting access keeps its
payload. A terminal row cannot promise its successor. A redirect
invalidates the wrong-path snapshot. The assertions check matching
live positions, pop on promise and absence of pending users of a
replaced row. [fb1eb6c](https://github.com/Ypologist/KryptoNyte/commit/fb1eb6c23da6850922701abad6aaea229e0b6487)
adds the ordered tests, including more than eight rows, a blocked
store, an older store followed by a fault, and a branch past a store.

## Read the events

The independent MUL test rotates 16 destinations. For each row below
the five counts are clocks with zero through four operations. A
diagnostic interval includes the first and last edge of the named
event on the kernel PCs. A program also includes setup and exit.
The stand-alone four-lane test in [MUL4](MUL4.md) drives 1,024
consecutive sets of four with different signed functions. It has
neither scheduler nor retirement constraints.

| Independent MUL | 0 | 1 | 2 | 3 | 4 | Span | Operations/clock | Longest run of four |
|---|---:|---:|---:|---:|---:|---:|---:|---:|
| One, product grants | 0 | 4096 | 0 | 0 | 0 | 4096 | 1.000 | 0 |
| C, product grants | 1022 | 0 | 0 | 0 | 1024 | 2046 | 2.002 | 6 |
| C, retirements | 1023 | 0 | 0 | 0 | 1024 | 2047 | 2.001 | 1 |
| Flow, product grants | 254 | 0 | 0 | 0 | 1024 | 1278 | 3.205 | 8 |
| Flow, retirements | 254 | 0 | 0 | 0 | 1024 | 1278 | 3.205 | 8 |

The first eight product rows issue on edges 11–18, then retire on
19–26. Row one frees its place at 19. The replacement needs two
clocks to reach selection, so it issues at 21 and retires at 29.
There are no product retirements on 27 or 28. In steady state
eight rows circulate every ten clocks, or 3.2 products per clock.
The span excludes the final two empty clocks. The whole program
retires 4,103 instructions in 1,301 clocks. The same pattern holds for
the rotating mix of low and signed/unsigned high products. All 4,095
grant intervals in the dependent MUL chain remain five clocks.

| 1,024 checked outputs | C cycles | Flow cycles | C IPC | Flow IPC |
|---|---:|---:|---:|---:|
| One window at a time, register operands | 5380 | 4388 | 1.33234 | 1.63355 |
| Four interleaved windows, register operands | 3583 | 3071 | 2.00056 | 2.33409 |
| Compiled O1 kernel with memory | 24874 | 24619 | 0.40199 | 0.40615 |
| Compiled O3 kernel with memory | 24618 | 24364 | 0.40097 | 0.40515 |

The interleaved body is seven groups of four, in the order MUL, MUL,
ADD, MUL, ADD, MUL, ADD. The first four product groups win at 13,
14, 15 and 16. Their dependent sums win at 19, 23 and 27. Observe
the product gap of five and the ordinary ALU gap of four. The
scheduler uses available future groups, but can see only eight rows.
All 1,792 nonempty retirement edges have width four. Another 1,279
are empty. A fourth multiplier cannot remove a chain of additions.

The compiled interval starts just after the call retires and includes
the return. At O1 the grant counts in this interval are
18,322 / 4,110 / 1,284 / 261 / 642. They include overlapping and
discarded work. The architectural retire counts are
17,055 / 5,897 / 899 / 768 / 0. The weighted sum is 9,999. No
four-wide retire opportunity was needed to produce this result.

## Timing and validation

OpenSTA on the matched ASAP7 RVT TT mapping uses 0.70 V, 25 °C,
a 1,000 ps ideal clock, 50 ps input transitions, zero I/O delays,
2 fF outputs and no wire parasitics. The limiting register path
moves from the operand bypass at 658.3029 ps to `pending_0[4]`
through issue selection to `read_u_decoded_op_pc[0]` at 676.1512 ps.
That is 45.1719 ps clock-to-Q, 622.3222 ps logic and 8.6571 ps setup.
Twelve logic levels include 227.9676 ps of buffers. Maximum fanout is
10. The all-path limit is 680.6860 ps at the pending counter output.
The mapped design has 261,787 cells, 27,455 registers and
25,339.17978 µm² of cell area versus C's 23,667.83064 µm².
Saving 255 O1 kernel cycles is insufficient to offset the period
increase. The time estimate rises from 16.375 to 16.646 µs.

The gate uses three Scala cases, Verilator lint, 40 RV32I and four
Zmmul architectural ELFs versus Spike under immediate and variable
waits, and eight directed ELF runs. The additional six rate/recurrence
programs use an independent trace checker and Spike. Keep all hardware
estimates at the mapped register boundary. The data port assumes a
direct zero-wait scratchpad during the performance runs.
