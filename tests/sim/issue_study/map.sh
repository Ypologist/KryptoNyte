#!/usr/bin/env bash
# Generate all tops using check_issue.sh before mapping.
set -euo pipefail
cd "$(dirname "$0")"
: "${LIBERTY:?Set LIBERTY to NangateOpenCellLibrary_typical.lib}"
export LIBERTY
constraints="$PWD/abc.constr"
for width in 1 2 3 4; do
  export TOP=RiscvSuperscalar${width}Way
  if [[ $width == 1 ]]; then TOP=RiscvSingleIssue; fi
  out="$PWD/../build/study/synth$width"
  mkdir -p "$out"
  export NETLIST="$out/netlist.v"
  (
    cd "../../../rtl/DuoIssueNyte/rv32i/generated/$width"
    yosys -p "
      read_verilog -sv RiscvALU.sv RiscvImmGen.sv RiscvDecoder.sv $TOP.sv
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
    case $width in
      1) tie="assign io_issued[2:1] = 2'h0;"; pins=$'  io_issued[1]\n  io_issued[2]' ;;
      2|3) tie="assign io_issued[2] = 1'h0;"; pins="  io_issued[2]" ;;
      *) exit 1 ;;
    esac
    grep -F "$tie" "$NETLIST"
    [[ $(grep -c '^Warning:' "$out/sta.log") == 1 ]]
    [[ $(sed -n '/^Warning: There .*unconstrained endpoint/,/^Overall setup path/{ /^  /p; }' "$out/sta.log") == "$pins" ]]
  fi
  grep 'Chip area' "$out/map.log"
  grep -E 'Startpoint:|Endpoint:|worst slack' "$out/sta.log"
done
