# RV32I timing paths on ASAP7

Start with the [measurement tables](RESULTS.md) for the distinction between a
measured RTL count, a mapped estimate and a physical implementation experiment.
The [balanced recovery study](BALANCE.md) adds one optional build to
the 18 original ASAP7 configurations. All physical comparisons here
use ASAP7. The archived Nangate45 numbers are historical diagnostics.
Use scratch directories outside the source tree.

See [the scalar feedback study](CYCLE.md) and [the DeepNyte change
record](DRAIN.md) for the 666.667 ps engineering budget. The latter
also includes reproduction commands, exact trial revisions, rejected
partitions, and the eight optional intermediate inputs for
`study.sh` and `report.py --trials`.

## Recreate the inputs

The public [ASAP7 cell library](https://github.com/The-OpenROAD-Project/asap7sc7p5t_28/tree/f970bd3c3292b79ae4d022a3ec80533534614066)
is the `asap7sc7p5t_28` submodule of
[ASAP7](https://github.com/The-OpenROAD-Project/asap7/tree/d24f8b857ff74cf5b21ab18a7e1b11a3954c449b).
Use the following Bash commands with Python 3.10+, 7-Zip, Yosys 0.52
(`fee39a3`, including its ABC) and OpenSTA 3.1.0. The study used the
`sta` and `openroad` binaries from OpenROAD `26Q2-1164-g08f67ee5ec`.
Use absolute paths and a scratch path without spaces for Yosys `tee`.
Run from the KryptoNyte root. Set `scratch` to an empty build directory,
`cells` to the cell repository and `flows` to the public
[OpenROAD-flow-scripts checkout](https://github.com/The-OpenROAD-Project/OpenROAD-flow-scripts/tree/df44b09f7fa26c05714b9670d860253315c9145d).

```bash
export PD="$PWD/physical_design/asap7"
export ORFS="$flows/flow/platforms/asap7"
export ASAP7_LIB="$scratch/core.lib" ASAP7_OUT="$scratch/mapped"
mkdir -p "$scratch/lib"
for family in INVBUF SIMPLE SEQ
do
  7zz x -o"$scratch/lib" "$cells"/LIB/NLDM/asap7sc7p5t_"$family"_RVT_TT_nldm_*.lib.7z
done
python3 "$PD/library.py" "$scratch/lib" "$ASAP7_LIB"
```

The library builder verifies the original file hashes, copies 37 INVBUF,
56 SIMPLE and 33 SEQ cells, and uses the SIMPLE header with the missing
SEQ templates. The resulting SHA-256 is
`86f53ce9a8ab73857f4020a5db7dd82694bef2162572c432ecda7c27e22ad0fa`.
This reproduces the historical core view. Adding AO/OA or changing the
header creates a different experiment.

### Isolate a library or ABC change

For a controlled comparison, extract the AO and OA archives alongside
the three families above. Set `ASAP7_NLDM` to the directory of extracted
files. All five must be the RVT TT NLDM files from the same revision.

~~~bash
for family in AO OA; do
  7zz x -o"$scratch/lib" "$cells"/LIB/NLDM/asap7sc7p5t_"$family"_RVT_TT_nldm_*.lib.7z
done
export ASAP7_NLDM="$scratch/lib"
for view in core oa ao full; do
  python3 "$PD/library.py" "$ASAP7_NLDM" "$scratch/$view.lib" --view "$view"
done
python3 -B "$PD/test_views.py"
~~~

| View | Families added to the original three | Liberty definitions |
| --- | --- | ---: |
| `core` (default) | None | 126 |
| `oa` | OA | 160 |
| `ao` | AO | 168 |
| `full` | AO and OA | 202 |

The generator verifies every family and the assembled bytes. The tests
also compare the common cell bodies. ABC reports a smaller number when
it skips sequential cells or cells with no combinational function. Match
the Liberty digest before attributing a result to a previous experiment.

Set `ASAP7_ABC` to the absolute executable path to use the same ABC
with different Yosys versions. Use a path without spaces. The mapper
records `abc.sha256` when this override is active. Unset it to let
Yosys invoke its usual ABC. Keep the input RTL files, library,
`core.abc`, `load.constr`, `core.sdc` and STA executable fixed across a
Yosys comparison. For a library comparison fix both tools, set
`ASAP7_LIB` to each view in turn and use the same view for mapping
and timing. Use a fresh output directory for every row and verify
the RTL and cell inventories. Report the clocked register paths and
the unrestricted paths separately.

The mapping script refuses to reuse a directory containing an earlier
RTL or ABC digest. When Yosys offers `dump -readable`, the script uses
it to record the register names needed by the path checker. This
changes the diagnostic dump only. Compare `names.v` and `netlist.v`
before attributing a timing change to the diagnostic format.

### Record one replay point

The [isolated build instructions](../../tests/sim/REPLAY.md) describe how
to freeze a source revision and select the generator, separately from
the mapping step. First record the raw input digest. For a repeated
run, take it from the original run or an independent build. The
default table in `inputs.sha256` belongs to the original elaborations.

~~~bash
export ASAP7_ABC="$(command -v yosys-abc)"
export ASAP7_LEF="$ORFS/lef/asap7sc7p5t_28_R_1x_220121a.lef"
expected=$(awk '$2=="cycle" {print $1}' "$PD/inputs.sha256")
python3 -B "$PD/replay_point.py" control RiscvCycle "$CYCLE" \
  --sha256 "$expected" --lef "$ASAP7_LEF" --view core
export ASAP7_RECEIPT="$ASAP7_OUT/control"
python3 -B -m unittest discover -s "$PD" -p 'test_*.py' -v
~~~

`CYCLE` must point to the corresponding raw RTL directory. A new
firtool banner changes its fingerprint even if every logic line
matches. Record both digests. Keep the old lock intact.
The wrapper runs the same `map.sh` and `sta.sh` as the whole study.
It refuses an occupied output, checks the inputs before and after
the run and writes `receipt.json` only after validating the tool
reports. The receipt includes the LEF, Liberty, tools and constraints
by digest. Keep reports and generated files outside Git.

### Match a generator to a recorded input

Use separate source trees or save the generated directories at each
revision. Run `sbt 'runMain scabook.riscv.Generator arguments'` from
`rtl/<project>/rv32i`, substituting the generator and arguments in the
table. Export each variable as the absolute path of that project's
`generated` directory. Run one generator invocation per argument value.
In the [textbook checkout](https://github.com/glossner/Structured_Computer_Architecture/tree/3f1a54d34e41f80f613398598d867fb327ad218d/RTL/Chisel)
use `sbt 'runMain generators.GenerateRiscvCores' 'runMain generators.GenerateAdders'`
from `RTL/Chisel` and export `BOOK_SYNTH` pointing to its `synth` directory.
The scalar lock remains `textbook-rv32i-v1.0.0`.

| Variable | Project | Generator and arguments | KryptoNyte commit |
|---|---|---|---|
| DUO56 | DuoIssueNyte | GenerateIssue 1, 2, 3, 4 | `f744d26efe45b7bc8c0bc763674a387890eea704` |
| ROB57 | ReorderNyte | GenerateReorder | `4899a920d0303e5a6ae09b2787bf0e43403c1b37` |
| SPEC58 | SpecuNyte | GenerateSpecu | `9c51016e4d010c0374fcd05278c86ec09d9d7b3a` |
| QUAD59 | QuadReorderNyte | GenerateQuad pair32, quad32, quad64 | `03392562b76e91dd9e7a100db808c515cab01f3b` |
| DEEP60 | DeepNyte | GenerateDeep | `cdb023a582c52edf470fd624a53d2b08c81e7dce` |
| CTRL61 | SpecuNyte | GenerateControl unified, early, combined | `b8abb23f9449ae780e3b95c0ab52769bee63eb6f` |

`inputs.sha256` records one fingerprint per configuration over the sorted
`sha256sum *.sv` lines. Generator changes can affect mapping even when
architectural results match. Use the exact elaborations above.

## Run the study

```bash
"$PD/study.sh"
"$PD/study.sh" check
python3 "$PD/report.py" "$ASAP7_OUT" "$ASAP7_LIB" \
  --lef "$ORFS/lef/asap7sc7p5t_28_R_1x_220121a.lef" \
  --study "$PWD/tests/sim/build/study" > "$scratch/mapped.csv"
"$PD/replay.sh" "$BOOK_SYNTH" "$scratch/legacy"
```

Omit `--study` for timing and area alone. For IPC supply the complete
[Chapter 19 run](https://github.com/glossner/Structured_Computer_Architecture/blob/3f1a54d34e41f80f613398598d867fb327ad218d/Latex/CHAPTER19.md)
including `manifest.json`, `measurements.json` and each named design's JSON.
The report checks per-image result, reference count and retirement digest
against the width-one run. It uses the geometric mean of the 22 IPCs for
each of the 13 designs with those workload results. The scalar examples
do not have that run. `replay.sh` exercises the older ABC recipe separately.

To isolate a single design in fresh scratch, run for example
`"$PD/map.sh" issue2 RiscvSuperscalar2Way "$DUO56/2"` followed by
`"$PD/sta.sh" "$ASAP7_OUT/issue2"`. Inspect `constraints.sdc`,
`setup.rpt`, `violations.rpt`, `hold.rpt`, `r2r.rpt` and `overall.rpt`.
The four endpoint classes report one worst path each. The checker compares
their maximum to the unfiltered maximum. Register labels are recovered from
the pre-ABC DFF connections, including inverted QN outputs. The paired
Verilog dumps must match by cell type, pin sequence and a one-to-one wire
mapping. `registers.py` makes the destination name filters explicit.
These subsets need not partition the design or capture every path through
a particular function.

## Physical comparison

Use the same prepared Liberty, mapped netlists and SDC. The ORFS platform
provides the 1× tech LEF `201209`, RVT cell LEF `220121a`, tracks, power
grid, `setRC.tcl` and `rcx_patterns.rules`. Keep each run in a fresh directory.

```bash
for n in issue1 issue3 issue4 reorder
do
  GLOBAL_ONLY=1 THREADS=3 "$PD/route.sh" "$ASAP7_OUT/$n" "$scratch/physical/$n"
done
for n in specu unified early combined quad32 deep
do
  GLOBAL_ONLY=1 THREADS=2 "$PD/route.sh" "$ASAP7_OUT/$n" "$scratch/physical/$n"
done
for n in pipe issue2
do
  THREADS=3 "$PD/route.sh" "$ASAP7_OUT/$n" "$scratch/physical/$n"
done
python3 "$PD/physical.py" "$scratch"/physical/* > "$scratch/physical.csv"
```

The flow inserts tie cells, requests 32% initial utilization on a square
floorplan, places pins on M4/M5, limits signals to M2–M7 and clocks to
M4–M7, and reserves 25% routing capacity. The placer raises the requested
0.47 target density to 0.49 (early) or 0.50 (others) with padding. Design repair, legalization,
clock-tree synthesis and hold repair precede global routing. Clocks
propagate from CTS onward. `placed` and `cts` use placement RC estimates.
`global` uses route guides and layer RC. `extracted` uses detailed wires
and OpenRCX parasitics read from SPEF. The flow does not tune setup to
the target or include external memory macros.

For a detailed run inspect `route.drc`, `annotated.rpt` and `reload.annotation`
even if the script succeeds. A fresh OpenROAD process loads the routed
database and SPEF, checks placement, routing, power connectivity and setup
constraints, and compares setup, register and minimum-path slack within
0.01 ps. Review the stage-specific `.drv` files for residual slew and
capacitance violations. Routing connectivity, electrical checks, setup
and hold are separate tests. No foundry DRC, LVS or signoff is implied.

To check internal hold separately, run the following from a physical
directory, setting `threads` to its original thread count. This reconstructs
the global routes from the saved CTS database. Reading only a guide file
does not restore the RC estimates. Compare the guides, the max/min slack
pair in `replay.log` and the corresponding `STAGE global` lines in
`route.log` before using the register-only minimum in `replay.hold`.

```bash
openroad -threads "$threads" -no_init -exit "$PD/replay_global.tcl" > replay.log 2>&1
cmp route.guide replay.guide
grep 'worst slack' replay.log
grep -A3 'STAGE global' route.log
```

Export `MAPPED` pointing to the design’s mapping directory before
running `replay_global.tcl` to report the worst internal paths ending at
the same named destination groups as mapped STA. The number of recovered
registers in each group must match. Check `replay.control`, `replay.rename`,
`replay.issue` and `replay.writeback` when those groups exist.
