#!/usr/bin/env bash
# Generate the target using check_window.sh before mapping.
set -euo pipefail
cd "$(dirname "$0")"
: "${LIBERTY:?Set LIBERTY to NangateOpenCellLibrary_typical.lib}"
export LIBERTY
constraints="$PWD/abc.constr"
case "${1:-}" in
  deep) project=DeepNyte/rv32i/generated ;;
  specu) project=SpecuNyte/rv32i/generated ;;
  pair32|quad32|quad64) project=QuadReorderNyte/rv32i/generated/$1 ;;
  *) echo "Supply the speculative build name" >&2; exit 1 ;;
esac
export TOP=RiscvSpeculative
out="$PWD/../build/study/synth-$1"
mkdir -p "$out"
export NETLIST="$out/netlist.v"
(
  cd "../../../rtl/$project"
  yosys -p "
    read_verilog -sv *.sv
    hierarchy -check -top $TOP
    synth -top $TOP -flatten -noabc
    dfflibmap -liberty \"$LIBERTY\"
    abc -constr \"$constraints\" -D 10000 -liberty \"$LIBERTY\"
    clean
    stat -liberty \"$LIBERTY\"
    write_verilog -simple-lhs -noattr -noexpr -nodec \"$NETLIST\"
  " > "$out/map.log" 2>&1
)
sta -no_init -exit timing.tcl > "$out/sta.log" 2>&1
# Older OpenSTA versions list the unused high bits of the fixed-width
# issue counter as unconstrained endpoints. Check the actual tie-offs.
if grep -E '^Error:|No paths found' "$out/sta.log"; then exit 1; fi
if grep -q '^Warning:' "$out/sta.log"; then
  [[ ( $1 == specu || $1 == pair32 ) && $(grep -c '^Warning:' "$out/sta.log") == 1 ]]
  grep -Fx 'Warning: There are 4 unconstrained endpoints.' "$out/sta.log"
  for pin in events_allocated events_freed events_predictedTaken io_issued; do
    grep -Fx "  ${pin}[2]" "$out/sta.log"
    grep -Fx "  assign ${pin}[2] = 1'h0;" "$NETLIST"
  done
fi
grep -E 'Warning:|Startpoint:|Endpoint:|worst slack' "$out/sta.log"
grep -E 'Number of cells:|Chip area' "$out/map.log"
