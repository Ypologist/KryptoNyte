# Which array accesses need a selector?

Run this lab next to [the matched timing flow](README.md). It asks a
question that has to come before allocating a clock budget. Which
logical reads and writes does the generated design actually describe?
Do they all require independent address selection? This experiment
ends before technology mapping.

## Reproduce the inputs

Start at the KryptoNyte root. Use Chisel from the project build, the
pinned HardFloat source, Yosys 0.52, Bash and Python 3. Use a new
scratch directory. An active JVM or a synthesis process needs its own
memory budget. Run the two inventories sequentially.

~~~sh
set -e
here=$PWD
rv=$here/rtl/SummitNyte/rv64gc
tool=$here/physical_design/summitnyte
out=$(mktemp -d)
(cd "$rv" && python3 prepare.py && sbt -J-Xmx5G \
  "runMain scabook.riscv.GenerateSummit confluence" \
  "runMain scabook.riscv.GenerateSummit cairn10")
for core in confluence cairn10
do
    bash "$tool/storage.sh" "$rv/generated/$core" "$out/$core"
done
(cd "$tool" && python3 -B -m unittest -v test_storage.py)
python3 -B "$tool/check_storage.py" "$out"
~~~

The generated sources for each configuration drive Yosys with the
same top, `Confluence`. The script checks hierarchy, lowers processes
and removes dead logic. It preserves module boundaries so students can
inspect the connections on individual arrays in `connections.il`.
Keep `design.json`, `generated.sha256`, `version`, `inventory.log`
and `storage.csv` together. To recheck an existing inventory, run
`python3 -B storage.py DIRECTORY`. This regenerates the CSV.

## Read the results

Rows describe one array instance inside its parent module definition.
Multiply its `bits` by `copies` to account for repeated parents. Add
the internal arrays printed by the script. The result must equal the
hierarchical count reported by Yosys. Summing module definitions without
multiplicity loses the second window and the second memory-management
unit, among other state.

The first pass counts read and write operations in each memory wrapper.
The second reads each instance's address connections. For each side the
CSV gives the number of pins, the number tied to fixed indices, and the
number of distinct **nonconstant address expressions**. Equal expressions
can have different enables, so counting expressions cannot establish a
physical port count. Distinct expressions may also be logically related.
For each emitted wrapper every address pin must be present. An inline
array such as a lookup ROM has no wrapper pins, so it contributes to
the memory totals only.

Both inputs come from the same source tree at
[50cb9e6](https://github.com/Ypologist/KryptoNyte/tree/50cb9e6e6d98faa6a63d7e418813236e5ea4c236/rtl/SummitNyte/rv64gc).
The eight-wide configuration is the retained Confluence preset. Cairn10
combines many additional mechanisms. A difference between them cannot
isolate the cost of width alone.

| Both contexts together | Confluence | Cairn10 |
|---|---:|---:|
| All inferred memories | 40 | 105 |
| All inferred bits | 1,170,688 | 2,105,024 |
| Bits in wrappers | 1,170,688 | 1,973,952 |
| Read connections on wrappers | 624 | 1,764 |
| Fixed read indices | 256 | 320 |
| Distinct variable read expressions, summed per instance | 366 | 1,342 |
| Write connections on wrappers | 274 | 622 |
| Distinct variable write expressions, summed per instance | 274 | 602 |

Cairn10 also has two CoveRound instances with sixteen internal arrays
and 65,536 bits apiece. Hence \(1,973,952 + 2(65,536) = 2,105,024\).
The totals exclude state described as individual flops, the separately
generated Terrace cache slices, the platform and backing memory. They
are neither cell counts nor a memory macro budget.

## Trace the connections

Use [PackedWindow.scala](../../rtl/SummitNyte/rv64gc/src/main/scala/scabook/riscv/PackedWindow.scala)
and the following instances in one window. Each row has a second copy
for the other hart. Counts in the last two columns exclude fixed indices.

| Cairn10 instance | Bits | Reads | Fixed reads | Writes | Distinct read expressions | Distinct write expressions |
|---|---:|---:|---:|---:|---:|---:|
| savedAddress_ext | 10,240 | 180 | 160 | 10 | 10 | 10 |
| maps_ext | 122,880 | 1 | 0 | 10 | 1 | 10 |
| stacks_ext | 83,200 | 2 | 0 | 10 | 1 | 10 |
| value_ext | 16,384 | 86 | 0 | 50 | 66 | 40 |
| upper_ext | 16,384 | 46 | 0 | 6 | 46 | 6 |

* **Snoop and revalidation.** The `stale` computation uses a fixed
  `savedAddress(i.U)` for each of the 160 positions to compare the word
  address against peer stores. Those comparisons need access to the
  contents, but no per-row index multiplexer. The remaining twenty reads
  form pairs with ten different indices derived from the retirement
  head. One consumer checks a previous read and another trains the
  predictor. See `at`, `addresses`, `verify` and `train`. The original
  control has 128 fixed reads and eight variable ones.
* **Checkpoint recovery.** In `maps` the 96 architectural names each
  need eight bits to identify one of 256 physical names. Reserving space
  for 160 snapshots takes \(160 \times 96 \times 8 = 122,880\) bits.
  Writes are conditional on control instructions. Both stack lookups
  use `cut`. Counting two stack address pins as two unrelated selectors
  overstates the selection problem.
* **Low result word.** In `record`, ten simple positions and their ten
  possible Weave partners can present results. The shared return vector
  adds ten positions for two product, two quotient and six floating-point
  paths. Two other sets of ten writes appear at allocation for Relay
  guesses and Fold values. A guessed load and a folded operation cannot
  be the same instruction. The two sets share destination indices.
  Across all five sources the instance has 50 logical connections but
  40 distinct write address expressions. This does not prove that 40
  writes can be enabled together. In particular, a disabled runtime
  option can leave physical logic in a selectable implementation.

**Question.** If every fixed read became a wire, would that remove all
the cost of the peer-store check?

**Answer.** No. Even without selection there are still 160 comparisons
per snoop source in one window, their result masks and the distribution
of the peer address. A later implementation that changes that check
must preserve the overlap test through completion, rollback and
retirement. Only a mapped netlist can identify the limiting path.
