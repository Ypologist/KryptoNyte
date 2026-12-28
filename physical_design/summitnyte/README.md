# Matched SummitNyte timing laboratory

Start with the [logical storage inventory](STORAGE.md) to identify
address selection, fixed taps and repeated expressions before mapping.
Then use the [isolated execution and front-end paths](ELEMENTS.md) to relate edge
counts to measured register and interface delays in Cairn10.

Use generated Chisel only. The comparison is flattened standard-cell
mapping followed by clocked OpenSTA, with the same public
[ASAP7 scripts and input preparation](https://github.com/Ypologist/KryptoNyte/tree/19f9676a96113524b77ecbbfc297451db99dc6c4/physical_design/asap7)
as the prior RV32 series. Point PD to that exact directory in a separate
checkout. Select the RVT TT library at 0.70 V and 25 C described there.
The three families are INVBUF, SIMPLE and SEQ. Adding extra gates or
a different threshold voltage changes the experiment. The driver checks
the combined Liberty SHA-256. Use Yosys 0.52 and OpenSTA 3.1.0.

Set absolute paths for PD, ASAP7_LIB and ASAP7_OUT. The output path
must be writable without spaces. A short symlink to scratch works.
Use distinct output directories for each source revision. Leave ample
RAM for flattened memories. The largest direct-memory configuration
maps to over five million cells. Avoid mapping the multi-megabyte cache
hierarchy as individual registers.

```sh
export PD ASAP7_LIB ASAP7_OUT
p="$PWD/rtl/SummitNyte/rv64gc"
q="$PWD/physical_design/summitnyte"
(cd "$p" && python3 prepare.py && sbt "runMain scabook.riscv.GenerateSummit flight")
"$q/check.sh" flight "$p/generated/flight"
```

Use the corresponding source in each row to regenerate its RTL. Run
check.sh from the experiment checkout. The first argument selects the
source preset. The second names the directory that contains the generated
SystemVerilog. To check a saved map, give `--existing` in place of that
directory and retain the recorded RTL and netlist hashes.

| Source at Ypologist/KryptoNyte | Presets | Top |
|---|---|---|
| 0eeb6189cfb19bdd1b9b75f8fbc5edd342db0f0a | hart | SummitHart |
| 0eeb6189cfb19bdd1b9b75f8fbc5edd342db0f0a | alu, mul, div, fpu, mmu | IntegerLane, ProductLane, QuotientLane, FloatingLane, Sv39 |
| 6e851e54b5b4065b51e68991e5988454fe81d273 | small, wide, large | SummitSystem |
| 582df2b3dd81f9c2f1c093acfeec628a9afb326c | piped, fma, six | SummitHart, FmaPipe, SummitSystem |
| f3b8e129cc121784341186546d9a1036938cb9b1 | flight-hart, flight | SummitHart, SummitSystem |
| 07894bda39d853242c6631df0bb0b8dafb39e030 | paired | SummitSystem |

The alphanumeric output directory for flight-hart is flightctl. All
other directory names match the preset. The script maps each preset
separately. To examine capture groups under unchanged constraints, choose
a fresh GROUPS_OUT for each map and use the public core.sdc.

```sh
export GROUPS_OUT="$ASAP7_OUT/groups-flight"
(
  cd "$ASAP7_OUT/flight"
  sha256sum -c netlist.sha256
  python3 "$q/endpoints.py" . "$GROUPS_OUT"
  sta -threads 2 -no_init -exit "$q/endpoints.tcl"
  python3 "$q/budgets.py" . "$GROUPS_OUT" >"$GROUPS_OUT/paths.csv"
)
```

The clock period constraint and ABC target are 1,000 ps. Nonclock input
transitions are 50 ps, input and output delays zero, output loads 2 fF.
Report the first slack in r2r.rpt and overall.rpt separately. The
period in ps is 1,000 minus setup slack. Check sta.log completion and units,
setup.rpt, violations.rpt and hold.rpt. Read cell area in square micrometers
from the Yosys Liberty statistic. A violation-free electrical report
does not imply timing closure. No place and route, extracted wires,
macro characterization or clock-tree delay enters the calculation.

| Unit | Area (µm²) | R2R (ps) | All paths (ps) |
|---|---:|---:|---:|
| Simple integer | 485.92 | n/a | 1134.1880 |
| Product | 2682.87 | 1220.6889 | 1220.6889 |
| Quotient | 338.61 | 892.9968 | 1231.5111 |
| Original FP | 4694.37 | 1023.2218 | 6947.7949 |
| Seven-stage arithmetic | 3968.98 | 1901.4470 | 1901.4470 |
| Sv39 control | 896.20 | 645.7188 | 657.5656 |

The simple integer unit is combinational. Its first attempt to use the
register flow had no legal endpoints. comb.tcl uses a virtual clock and
the same boundary loads to time its input-to-output path. Unit measurements
cannot be multiplied by the lane count to obtain the integrated area or
substituted for a processor clock. A seven-stage FMA and the original
general FP block implement different operation sets.
