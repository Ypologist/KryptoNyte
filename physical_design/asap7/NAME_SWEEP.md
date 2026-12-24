# When does a wider free list stop helping?

A four-wide rename stage needs both a place to put instructions and
names for their results. These are different resources. Keep one
RV32I hart, ten stages through completion, independent in-order
commit, two head snapshots, four issue banks, the same predictor
and one ordered memory port. Each of the eight ROB rows has four
slots. Use the same 32 architectural names, including fixed `x0`.
Only the size of the physical register file changes.

## Revisions and boundaries

* [Deep and the 64-name Retimed control](https://github.com/Ypologist/KryptoNyte/tree/9f931189828efd24105db3e6f75d7ba4a48270e8)
  both sustain 3.5 independent additions per clock. Use Retimed
  throughout the sweep so physical writes stay registered.
* [Credit](CREDIT.md) gives Retimed one extra packet at
  [3cd8736](https://github.com/Ypologist/KryptoNyte/commit/3cd8736571d59ed8139fa880c02666b85c840f27).
  [224bffe](https://github.com/Ypologist/KryptoNyte/tree/224bffe63043c148542ab549ce72aa7d63e05f03)
  is the tested 68-name comparison.
* [c3aced4](https://github.com/Ypologist/KryptoNyte/commit/c3aced440a50ebb7425e55812ebd224b7dd2970e)
  adds two settings in [GenerateDeep.scala](../../rtl/DeepNyte/rv32i/src/main/scala/scabook/riscv/GenerateDeep.scala).
  The [held-port regression](https://github.com/Ypologist/KryptoNyte/commit/aa9d19209ad715914beb73d9653c3b07915bdbf8)
  and [study runner](https://github.com/Ypologist/KryptoNyte/commit/04ac5a1365b01c0c2444951bec416ad4b3d5e75f)
  complete the comparison. The shared pipeline and previous settings are unchanged.

```scala
val names72 = credit.copy(extraRegisters = 8)
val names76 = credit.copy(extraRegisters = 12)
```

[Window and RiscvSpeculative](../../rtl/SpecuNyte/rv32i/src/main/scala/scabook/riscv/RiscvSpeculative.scala)
set `phys = 32 + entries + extraRegisters`. The tag width grows from
six bits to seven at 68. Seven bits suffice for 72 and 76 too.
All four versions have the same issue and retirement widths.

```text
             Reserve                    Insert                     Release
decode guard -> renameMask -> dispatchMask -> eight ROB rows -> in-order commit
    ^                                                             |
    +---------------- free and credits on next edge --------------+
```

With a valid packet, `blockedPrf` checks for four free names even
when fewer lanes write. Only actual writers debit the free list.
A writer to a nonzero register needs a new physical name. It retains
the old mapping for recovery until retirement releases that old
name. The RTL checks the credit count against the mask. No variant
uses a return in the allocator on the same clock.

## A missing packet

| Names | Initially free | Free entering clock 11 | Allocated / returned | Free next | PRF blocks | Longest full commit run | Incremental ADDIs/clock |
|---:|---:|---:|---:|---:|---:|---:|---:|
| 64 | 32 | 0 | 0 / 4 | 4 | 1,170 | 7 | 3.5 |
| 68 | 36 | 4 | 4 / 4 | 4 | 0 | 8,192 | 4 |
| 72 | 40 | 8 | 4 / 4 | 8 | 0 | 8,192 | 4 |
| 76 | 44 | 12 | 4 / 4 | 12 | 0 | 8,192 | 4 |

On clock 11 six rows hold 24 writers. Two four-writer packets
between reservation and insertion use the other eight names.
The first missed reservation leaves issue empty on 13 and commit
empty on 18. With 64 names the gap recurs every eight clocks.
All 1,170 PRF blocks occur with a row free. There are three
separate ROB blocks at the tail. The short and long streams take
1,185 and 9,377 clocks at 64, then 1,039 and 8,207 at every larger
size. Divide the difference of 28,672 useful additions by the
difference in clocks. Each long run retires 32,768 additions plus
the same three mailbox instructions.

The [shared test](../../rtl/SpecuNyte/rv32i/src/test/scala/scabook/riscv/SpeculationSpec.scala)
holds the oldest load for 40 clocks. In the dense case both new
sizes reach 40 live reservations. With a row free, there can be at
most 28 resident writers and eight in transit. With no dispatch
packet, the bound is 32 and four. Either way 72 names leave at
least four free. A name shortage can therefore occur only with
blocked dispatch. The test sees both guards together for at least
eight clocks at 72. At 76 a further packet remains free even at
peak occupancy. Sparse packets still fill the ROB. Recovery and
fault paths must restore ownership separately. Inferring live
names from allocations minus returns alone is valid only on the
unflushed trace used here.

## A program with overlapping guards

Here are all 2,993,214 clocks of the original `nettle-aes` run,
classified only where the PRF guard is set. All four runs retire
the same 3,662,985 instructions. Three disjoint columns sum to
the PRF count. The last column is a separate view.

| Names | Row free | Full, no dispatch request | Both guards | Total PRF | Assigned name code |
|---:|---:|---:|---:|---:|---:|
| 64 | 1,659,195 | 92,603 | 42,973 | 1,794,771 | 1,498,196 |
| 68 | 541,155 | 931,426 | 267,261 | 1,739,842 | 1,228,143 |
| 72 | 0 | 0 | 1,272,542 | 1,272,542 | 0 |
| 76 | 0 | 0 | 0 | 0 | 0 |

`blockedRob` requires a waiting dispatch packet and all eight rows
occupied. `io.block` selects one code per clock. Stop, redirect,
waiting memory, port conflict and blocked dispatch have priority over
`Block.waw`. Here `waw` counts assigned physical-name shortages.
It does not count ISA write-after-write dependencies. For example,
the 68-name code exceeds the number of shortages with a row free
because occupancy alone does not request dispatch. Elapsed time
cannot be inferred by adding guards or subtracting them from cycles.

## Mapped cost

Same ASAP7 RVT TT 0.70 V, 25 °C, 2 fF, ideal 1,000 ps clock,
50 ps input transition and zero I/O delays as the
[retirement study](RETIREMENT.md). The flop arrays are included.
The external scratchpad has no modeled delay. OpenSTA reports
the same worst register and all-path periods here. No design
closes the 1,000 ps target. This is a pre-layout estimate.

| Names | Cells | Flops | Area µm² | R2R and all ps | MHz | Worst endpoint from `head[0]` |
|---:|---:|---:|---:|---:|---:|---|
| 64 | 249,615 | 22,641 | 22,185.65700 | 1,140.3964 | 876.888 | `queues_3_ext.Memory[5][0]` |
| 68 | 257,133 | 23,201 | 22,821.17004 | 1,168.8634 | 855.532 | `completion_3_ext.Memory[7][26]` |
| 72 | 261,183 | 23,377 | 23,160.27168 | 1,136.4283 | 879.950 | `completion_3_ext.Memory[7][26]` |
| 76 | 265,662 | 23,553 | 23,493.86208 | 1,156.0768 | 864.994 | `busy[65]` |

| Names | Rename | Map | Dispatch | Queue | Completion | Scoreboard |
|---:|---:|---:|---:|---:|---:|---:|
| 64 | 1067.1200 | 1112.0850 | 982.8152 | 1140.3964 | 1114.2391 | 1133.5095 |
| 68 | 1015.2713 | 1061.5582 | 955.2917 | 1082.1075 | 1168.8634 | 1139.4376 |
| 72 | 1025.1038 | 1048.6290 | 965.2166 | 1091.9400 | 1136.4283 | 1129.6488 |
| 76 | 1017.8970 | 1055.5642 | 958.0033 | 1084.7332 | 1132.3237 | 1156.0768 |

Each value is the maximum delay in ps to that register family.
At 72 the longest path has 51.9148 ps clock-to-Q, 1,063.5365 ps
combinational and 20.9770 ps setup. At 76 the busy path costs
52.9289 + 1,083.0502 + 20.0977 ps. Changing array and tag sizes
changes synthesis and buffering throughout the control cone. The
small advantage of 72 over 64 in this map is sensitive to that
choice and could change after placement.

## Run the checks

Use the RISC-V, simulator and [mapping prerequisites](RETIREMENT.md).
Set `IMAGES` to the unchanged RV32I image workspace, `ILP` to the
textbook's `Latex/chapter19/ilp` directory and `W` to fresh scratch.
For exact control manifests run `retimed` and `credit` from the
revisions above, with `credit64` as the output label for `retimed`.
The Chapter 19 supplement supplies the four-way replay including
the clock-by-clock program observer.

```bash
set -euo pipefail
export LC_ALL=C ASAP7_OUT="$W/mapped"
s="$PWD/tests/sim"
pd="$PWD/physical_design/asap7"
for name in names72 names76; do
  bash tests/sim/check_window.sh "$name"
  sim="$s/build/${name}_sim"
  d="$W/raw/$name"
  python3 -B "$s/issue_study/cadence.py" --build "$s/build" --out "$d" "$name"
  python3 -B "$s/issue_study/retirement.py" --images "$IMAGES" \
    --reference "$ILP/observations.csv" --sim "$sim" --out "$d" --jobs 2
  "$pd/map.sh" "$name" RiscvSpeculative "$PWD/rtl/DeepNyte/rv32i/generated/$name"
  "$pd/sta.sh" "$ASAP7_OUT/$name"
  python3 -B "$pd/budget.py" "$ASAP7_OUT/$name" "$W/budgets/$name"
done
(cd rtl/DeepNyte/rv32i && sbt 'testOnly *DeepSpec *RetimedSpec *CreditSpec')
```

For each new setting, sbt, Verilator lint, 40 RV32I architectural
ELFs against Spike and the same 40 with variable memory waits passed.
The paired, width-stress, wraparound and speculation fixtures passed
at delays zero and six, with 45, 58, 38 and 471 retirements respectively.
All six cadence cases passed, including the dependent chain, pending
load and taken-branch cases. The original Deep, Retimed and Credit
sbt tests passed again. These checks cover the exercised educational
interface and make no compliance claim.
