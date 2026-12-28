# Where is the time spent in Cairn10?

Cairn10 has a two-edge product and a four-edge fused multiply-add.
An operation's edge count tells us when a consumer can ask for its
result. It leaves open how long each edge takes. Use the same generated
design as the [storage exercise](STORAGE.md) to study that question.

## Reproduction

Start in the repository root. Use the RV64GC sbt project, the pinned
HardFloat sources, Python 3.10 or later, Yosys 0.52, OpenSTA 3.1.0 and
the same RVT TT Liberty file as the [scalar timing lab](README.md).
The Liberty preparation and hashes are in the public flow at
[19f9676](https://github.com/Ypologist/KryptoNyte/tree/19f9676a96113524b77ecbbfc297451db99dc6c4/physical_design/asap7).
The driver checks all ten flow files it uses, the prepared Liberty
and the manifest of all 99 generated input files. A later elaboration
can assign different suffixes to similar modules.

Use a fresh output path without spaces. Set ASAP7_LIB to the absolute
path of the prepared library. A short symlink can point to scratch
space. Run one map at a time. Save the CSV outside the repository.

~~~sh
set -eo pipefail
here=$PWD
scratch=$(mktemp -d)
rev=19f9676a96113524b77ecbbfc297451db99dc6c4
git archive "$rev" physical_design/asap7 | tar -x -C "$scratch"
pd=$scratch/physical_design/asap7
rv=$here/rtl/SummitNyte/rv64gc
q=$here/physical_design/summitnyte
(cd "$rv" && python3 prepare.py && sbt -J-Xmx5G \
    "runMain scabook.riscv.GenerateSummit cairn10")
cd "$q"
python3 -B -m unittest -v test_measure
set -- product quotient half single double halfroot singleroot doubleroot
python3 -B measure.py "$pd" "$ASAP7_LIB" "$scratch/maps" "$@" \
    --map "$rv/generated/cairn10" > "$scratch/first.csv"
python3 -B measure.py "$pd" "$ASAP7_LIB" "$scratch/maps" "$@" > "$scratch/check.csv"
cmp "$scratch/first.csv" "$scratch/check.csv"
~~~

Omit `--map` to inspect a previous result. Each top is synthesized
independently, including all logic beneath it. The emitted constraints
must include a 1,000 ps ideal clock, 50 ps input transitions, zero
external delays and 2 fF on each output. The checker expects all ports
to have matching constraints and rejects added path exceptions. It
compares the registered names and area inventory against the map.
Yosys counts `$scopeinfo` records in the cell total. These are hierarchy
markers and have no Liberty area. Electrical violations and the minimum
register hold slack are reported separately.

The measurement covers cell delays and loading under the stated
constraints. It excludes routed wires, a clock tree, external caches
and surrounding scheduling and bypass logic. Each input is placed at
the block boundary. A whole-core clock or benchmark time cannot be
obtained from this table. Some blocks are contained in other blocks.
Do not add their areas together.

## How the signals reach the endpoints

* [Rapids.scala](../../rtl/SummitNyte/rv64gc/src/main/scala/scabook/riscv/Rapids.scala)
  registers four partial products and a signed correction. The next edge
  combines the cross products and selects the required half. The largest
  register delay runs from `parts_2[0]` to bit 63 of the result. The
  overall limit instead runs from input `io_a[3]` to `parts_0[63]`.
  The two measurements describe different stages.
* The integer divider in the same file consumes up to four dividend
  bits per step. The comparison, subtraction and selection for one
  bit determine the trial remainder for the next. The measured path
  from `y[1]` to `r[63]` crosses 72 combinational cells. Reducing the
  work per step can raise the number of steps. Check both quotient
  and remainder, including signed word forms and special inputs,
  before attributing a time gain to such a change.
* In [Shoal.scala](../../rtl/SummitNyte/rv64gc/src/main/scala/scabook/riscv/Shoal.scala)
  each `ArithmeticPipe` takes recoded inputs. The late-addend option
  delivers the two multiplicands to the alignment calculation when
  the addend arrives. The product has already been registered. The
  aligned sum passes through the post-multiply logic before the raw
  result is captured. The following stage rounds once. In all three
  precisions the limiting capture is the raw sign of result 2, the
  fused operation. The shorter add or multiply need not follow this
  same path.
* The `FractionPipe` rows each measure one fully pipelined divide
  and square-root recurrence shared between the two operations.
  One digit consumes the preceding remainder and partial result.
  For a 24-bit significand there are 25 digits in six groups of
  4, 4, 4, 4, 4 and 5. The additional first and last edges prepare
  the inputs and round the result. Check the actual launch and capture
  before selecting a group to rebalance.

## Results with the published constraints

Units are picoseconds for setup budgets and square micrometres for
the Liberty area sum. The R2R column includes launch, combinational
delay and setup. The last column includes all path classes, even if
the limiting endpoint is an interface. A larger number means a
longer required period. The 1,000 ps constraint is a common test
point. None of the eight blocks meets it in this mapping.

| Block | Cells | Registers | Area | R2R | All paths |
|---|---:|---:|---:|---:|---:|
| Product | 22,908 | 406 | 2,575.56 | 1,285.00 | 1,333.45 |
| Quotient | 7,491 | 333 | 651.58 | 2,819.07 | 2,819.07 |
| Arithmetic H | 5,016 | 218 | 436.42 | 1,879.62 | 1,879.62 |
| Arithmetic S | 12,387 | 365 | 1,092.19 | 2,458.43 | 2,458.43 |
| Arithmetic D | 35,140 | 656 | 3,180.98 | 3,239.40 | 3,239.40 |
| Divide or root H | 3,281 | 269 | 314.78 | 1,670.27 | 1,670.27 |
| Divide or root S | 11,527 | 650 | 1,056.80 | 3,017.13 | 3,017.13 |
| Divide or root D | 48,879 | 2,111 | 4,407.42 | 3,891.06 | 3,891.06 |

Both the electrical violation count and the setup-coverage warning
count are zero for these eight reports. The least reported hold slack
is 44.8844 ps. This ideal-clock calculation cannot establish hold
closure after routing. The Liberty reader reported output-origin
timing arcs in the source library. The checker excludes half- and
full-adder cells with those arcs from the accepted inventory.

**Question.** Why does a 13-edge double divider have a longer
mapped period than four-edge double arithmetic?

**Answer.** Splitting the quotient into groups still leaves several
digit decisions in one group. The longest measured path begins at
`last_REG_2_root` and ends at `last_REG_3_remainder[55]`.
The launch contributes 53.6119 ps, 97 logic cells contribute
3,816.7046 ps and setup adds 20.7460 ps. Their sum differs from the
reported 3,891.0630 ps by 0.0005 ps because each delay was printed
to four places. The arithmetic block has 129 cells on its longest
register path but a smaller logic sum of 3,183.7065 ps. Cell type,
load and slew matter as well as logic depth.

## Shared execution boundaries

Run the same driver with `short long` for the two enclosing modules.
Use fresh destinations for each new name. One `InletShort` can
handle scalar or packed work. One `InletRoots` handles the long
operations across two input positions. The isolated arithmetic
blocks above occur inside these designs.

| Block | Cells | Registers | Area | R2R | All paths |
|---|---:|---:|---:|---:|---:|
| InletShort | 214,915 | 5,775 | 19,840.26 | 3,710.92 | 4,024.21 |
| InletRoots | 147,308 | 9,154 | 13,573.76 | 3,912.60 | 3,912.60 |

The short-operation block tests two different paths into a fused
multiply-add. In the generated `InletShort.sv`, `r_3` follows
`io_op_bits_shape_wide` by two edges. This delayed width bit
controls selection of the low element of the late addend.
The longest register path reaches the low element's raw double
result sign through 131 logic cells. On an input path, bit 65
of the external addend reaches the high double element's raw
significand before rounding. The second path is longer by
313.2920 ps. A change limited to the low element could leave
the input limit intact.

Look up `io_addend[65]` in `inputs.rpt`, then follow the high
element in `InletShort.higher`. This is a useful place to compare
the dependency interval measured in the [late acceptance
experiment](../../tests/sim/summit/ESTUARY.md) and the work
required when the third operand finally arrives. Isolating the
block also removes the upstream bypass delay.

## Follow a signal through flattening

The `long` case measures [InletRoots](../../rtl/SummitNyte/rv64gc/src/main/scala/scabook/riscv/Inlet.scala),
including operand selection and outputs for two inputs across three
precisions. Each input's operation supplies the same square-root
decision to all three precision implementations. A valid bit
qualifies the result selected at the corresponding return date.

The longest reported path starts at `FractionPipe_1.last_REG_1_root`
and ends at `FractionPipe_3.last_REG_2_remainder[30]`. The first
name belongs to an instance of the single-precision module and the
second to double precision. Did one computation consume another
precision's result?

No. Search the emitted `names.v` for `last_REG_1_root`. The assignments
for instances 3 and 5 both name the control from instance 1. These
are aliases for the same operation choice on the second input. It
is a one-bit control path to a remainder, with no transfer of
arithmetic data between precisions. In the isolated double-precision
measurement a different group was limiting. The two delays cannot
be subtracted to obtain an extra mux delay.

## Front end and shared decode

Select `route intake` in a new invocation of the same mapping command.
Do the two maps serially. Mapping the queue to flip-flops and gates
takes substantially more memory and time than the individual arithmetic
maps. Allow scratch space for the flattened names, gate netlist and
reports. These measurements use the same ideal clock, I/O constraints
and area units as the tables above.

| Block | Cells | Registers | Area | R2R | All paths |
|---|---:|---:|---:|---:|---:|
| Horizon | 752,875 | 99,659 | 73,998.37 | 1,191.20 | 1,191.20 |
| SharedDecode | 2,102,512 | 13,958 | 132,076.91 | 6,940.79 | 6,940.79 |

[Horizon](../../rtl/SummitNyte/rv64gc/src/main/scala/scabook/riscv/Horizon.scala)
uses the number of queued routes to select a lookup PC. An empty
queue uses the current demand. Otherwise the lookup uses the cursor.
The 512-entry table supplies the next cursor on a matching tag, with
PC plus 64 as the fallback. The limiting path goes from `count[1]` to
`cursor[0]`. Seven buffers along that path contribute 462.8415 ps of
its 1,109.1741 ps logic delay.

The longest [SharedDecode](../../rtl/SummitNyte/rv64gc/src/main/scala/scabook/riscv/Reach.scala)
path goes from `occupied_1[28]` to `cells_ext.Memory[44][9]`. Its
47.9574 ps launch delay, 6,871.8578 ps through 219 combinational cells
and 20.9762 ps setup total about 6,940.79 ps. This is the write side
of the shared queue. Full instruction decoding occurs on the read
side. Each of the two allocation searches builds a list of 16 possible
positions. One starts from low indices and the other from high indices.
The shared admission credit limits the sum of new records to 16.
In each search `PriorityEncoderOH(avail)` selects a position, then
`avail & ~next` supplies the next search. In Chisel the loop constructs
dependent hardware on one edge.

**Question.** The queue holds 48 records and ten decoders can consume
ten instructions per clock. How many new records can the queue accept
on an edge that starts full and consumes ten?

**Answer.** Zero. The admission calculation uses the two old occupancy
masks. The ten newly available positions count toward credit on the
next edge. A change that used the current consumption as credit could
also add a downstream path back to the allocator. Replacing just the
priority searches should preserve this boundary.

### Test the ordering contract

Use the same elaboration as the maps, Verilator with assertions and a
C++17 compiler. The final argument must be a fresh directory.

~~~sh
JOBS=1 bash "$here/tests/sim/summit/check-intake.sh" \
    "$rv/generated/cairn10" "$scratch/intake-test"
~~~

The [reference](../../tests/sim/summit/intake-test.cpp) keeps an ordered
list for each hart without modeling physical positions. Incoming records
can be consumed immediately. A precise request substitutes one word on
a flushing hart. The peer keeps its queued work. The test includes
one-hart service, odd credit splits, stalls, index wrap and reset with
work buffered. Its ADDI and compressed NOP records test identity,
expansion and prediction metadata in transit. General ISA coverage
comes from the [processor tests](../../tests/sim/summit/README.md).

The run checked 40,828 decoder presentations over 4,088 driven edges.
Both harts received grants on 3,982 edges. One received all ten on
102 edges. There were 2,165 immediate consumptions of new arrivals
and 31 precise substitutions. A stalled record may be presented again.
These counts cannot be interpreted as instructions retired.
