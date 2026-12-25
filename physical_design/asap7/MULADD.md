# Two retirement records for one compound computation

[Flow](MULFLOW.md) at [deeb75f](https://github.com/Ypologist/KryptoNyte/commit/deeb75f61ec8db505ceea753d5824cdb5fef6896)
issues MUL and ADD separately. Its independent MUL grant interval is
one clock per bank. Its dependent MUL-to-ADD interval is five clocks.
The experiment below keeps its four banks, four product pipelines, 32
ROB positions, 80 registers, predictor, memory system and inputs. It
uses ordinary RV32I with Zmmul. No multiply-accumulate opcode is needed.

## Start with reaching definitions

Run `pairs.cpp` and `pairs.py` on the complete checked product traces
as described in [the replay instructions](../../tests/sim/issue_study/d7mul/README.md#repeat-the-row-exchange).
On the 21 O1 images, 468,401 ADDs immediately consume an adjacent low
product from 30 executed producer sites. O3 has 524,384 from 95.
These represent 0.328% and 0.378% of original retirement counts.
Each is only a potential pair. Proximity without the register
dependence is insufficient. The two arithmetic-only FIR schedules
have no adjacent pairs, even though every one of their 3,072 sums
uses a product. The compiled filter has 768 at O1 and 512 at O3.
Keep the archive's separate 68 opportunities out of all these counts.

## Carry the third input alongside the product

[f95f839](https://github.com/Ypologist/KryptoNyte/commit/f95f839d8a60c68fe5f2a6b2d185012da6e92baf)
adds `DeepWindow.muladd` and the optional `Window.compound` function.
In [RiscvSpeculative.scala](../../rtl/SpecuNyte/rv32i/src/main/scala/scabook/riscv/RiscvSpeculative.scala)
`matchPair` requires two valid, nonfaulting writers in adjacent slots
of one dispatch row. The second must be a register ADD whose renamed
sources use the first destination exactly once. The producer must be
low MUL. Keep the other source tag, operand orientation and link bit.
A grant requires both entries still pending, the third source ready
at sampling, and the next bank otherwise idle. The MUL must win
its ordinary selection. It never waits to form a pair. All other
uses take the existing path, including across packet boundaries.

```text
ordinary    MUL -> M1 | M2 | M3 | M4 -> product WB
                      later ADD grant -> X1 | X2 -> sum WB
paired      MUL -> M1 | M2 | M3 | M4 -> product WB
              c -> delay c | M3'| M4'-> sum WB in adjacent bank
```

[LaneMultiplier.scala](../../rtl/DeepNyte/rv32i/src/main/scala/scabook/riscv/LaneMultiplier.scala)
delays the addend by two edges, compresses it with the product's final
two rows in M3 and forms a second set of low-word byte sums and carry
propagates. M4 resolves both results. The add computes modulo 2^32.
Banks 0 through 2 can lead, banks 1 through 3 can follow. The paired
consumer takes the long validity and bypass path and reserves its own
completion slot. No packed fetch, decode, rename or ROB space is saved.
The issue histogram counts the two occupied lanes. An internal compound
operation count subtracts each *retired* linked follower once. A
speculatively issued pair can disappear before retirement.

## Keep the precise boundary

[d47be25](https://github.com/Ypologist/KryptoNyte/commit/d47be25eb0e29fd690409ffc85a304c02667cb2c)
adds separate grant and retirement counters and the tests. Each instruction
retains its original PC, bits, destination, result and in-order retirement
position. One case writes −14 then 3 to the same architectural register.
Another checks simultaneous links in both pairs of banks. A delayed load
supplying the third operand forces ordinary issue. A stalled older load
fault and a taken older branch each suppress a linked younger pair and
its dependent store. The educational synchronous trap interface has no
asynchronous interrupt injection.

An initial fixture incorrectly predicted two links despite competing
younger work. It now checks the busy fallback. A second fixture
makes that work dependent to exercise the idle follower. Three Scala
cases, Verilator lint, 40 RV32I and four product architectural ELFs
versus Spike with immediate and variable waits, eight directed ELF runs
and six cycle diagnostics pass.

## Where pairing helps and where it costs time

| Kernel | Eligible | Linked | Flow cycles | Pair cycles | Flow µs | Pair µs |
|---|---:|---:|---:|---:|---:|---:|
| Alternating dependent MUL and ADD | 2048 | 2047 | 18427 | 10240 | 12.459 | 7.966 |
| Four independent FIR outputs | 0 | 0 | 3071 | 3071 | 2.076 | 2.389 |
| Sliding FIR | 0 | 0 | 4388 | 4388 | 2.967 | 3.414 |
| O1 FIR with loads and stores | 768 | 130 | 24619 | 24611 | 16.646 | 19.145 |
| O3 FIR with loads and stores | 512 | 3 | 24364 | 24352 | 16.474 | 18.944 |

The alternating kernel retires 4,096 instructions regardless of pairing.
The grant intervals are 2,047 simultaneous, one of four clocks and
2,047 of five clocks. Its 10,240 retirement clocks contain 8,191
empty, two single and 2,047 double edges. Its full program takes
10,259 clocks versus 18,446. In the O1 FIR, 17,533 of Flow's 24,619
clocks have all eight rows occupied, pending instructions and no grants.
The kernel retires 1,412 loads and 1,024 stores with two corrections
and zero external waits. Those observations overlap. They do not isolate
a causal penalty for each access.

The same ASAP7 RVT TT mapping increases cell area from 25,339.17978
to 26,134.28550 µm² (271,960 cells, 28,121 registers). The path
`pending_0[5]` to `reserved_REG_1` takes 50.5877 ps clock-to-Q,
706.7052 ps logic and 20.6309 ps setup. It has 15 levels, maximum
fanout 10 and 233.5352 ps in buffers. The issue payload reaches
747.5505 ps. The register period and unrestricted period both reach
777.9237 ps, or 1,285.47 MHz. All 751 outputs including the four
additional event bits carry the same 2 fF load. The reduction
in cycles to break even at these periods must exceed 13.08%.
On the dependent kernel it does. The measured FIR timings provide no
reason to enable this pairing by default. These are mapped estimates
without routed parasitics.

[6983374](https://github.com/Ypologist/KryptoNyte/commit/69833744051b4fab0d718c287496effb5aafd67d)
keeps the control instance names unchanged. Introducing a new Chisel
temporary had renamed the generated product units even with pairing
disabled. The final generated files match the archived manifests for
Flow, C and the timed Pair build byte for byte.
[e072c4d](https://github.com/Ypologist/KryptoNyte/commit/e072c4d866b141f135e77dca1ef3c25cbb66e090)
checks the FIR memory and occupancy observations against the ordered
retirement PCs at each clock.
