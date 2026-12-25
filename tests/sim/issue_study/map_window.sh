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
  unified|early|combined) project=SpecuNyte/rv32i/generated/$1 ;;
  pair32|quad32|quad64) project=QuadReorderNyte/rv32i/generated/$1 ;;
  *) echo "Supply the speculative build name" >&2; exit 1 ;;
esac
export TOP=RiscvSpeculative
# Preserve the established ABC flow. A second, fixed mapper isolates
# structural path changes without a potentially long equivalence sweep.
case "${2:-}" in
  "") flow=; script= ;;
  --direct) flow=preview-; script="-script \"$PWD/window.abc\"" ;;
  *) echo "Expected an optional --direct" >&2; exit 1 ;;
esac
out="$PWD/../build/study/synth-${flow}$1"
mkdir -p "$out"
export NETLIST="$out/netlist.v"
(
  cd "../../../rtl/$project"
  yosys -p "
    read_verilog -sv *.sv
    hierarchy -check -top $TOP
    synth -top $TOP -flatten -noabc
    dfflibmap -liberty \"$LIBERTY\"
    abc $script -constr \"$constraints\" -D 10000 -liberty \"$LIBERTY\"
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
  [[ ( $1 == specu || $1 == pair32 || $1 == unified || $1 == early || $1 == combined ) && $(grep -c '^Warning:' "$out/sta.log") == 1 ]]
  # The two ABC scripts prove different subsets of the two-wide count
  # high bits constant. Check every reported endpoint and its actual tie.
  pins=$(sed -n '/^Warning: There .*unconstrained endpoint/,/^Overall setup path/{ /^  /p; }' "$out/sta.log")
  count=$(grep -c '^  ' <<<"$pins")
  grep -Fx "Warning: There are $count unconstrained endpoints." "$out/sta.log"
  while read -r pin; do
    case "$pin" in
      'events_allocated[2]'|'events_freed[2]'|'events_predictedTaken[2]'|'io_issued[2]') ;;
      *) echo "Unexpected unconstrained endpoint $pin" >&2; exit 1 ;;
    esac
    grep -Fx "  assign $pin = 1'h0;" "$NETLIST"
  done <<<"$pins"
fi
grep -E 'Warning:|Startpoint:|Endpoint:|worst slack' "$out/sta.log"
grep -E 'Number of cells:|Chip area' "$out/map.log"
