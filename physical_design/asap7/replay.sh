#!/usr/bin/env bash
# Reconstruct the old ABC recipe separately from the matched STA study.
set -euo pipefail
: "${ASAP7_LIB:?set the TT Liberty path}"
PD=$(cd "$(dirname "$0")" && pwd)
mkdir -p "$2"
out=$(cd "$2" && pwd)
cd "$1"
for folder in adders/{rca,cla,csa,bka,ksa} rv32i_{unpipelined,pipelined,pipelined_nofwd,pipelined_btfn,pipelined_gshare}; do
  (
  cd "$folder"
  flags=""; clean=""
  if [[ $folder == adders/* ]]; then
    files=(*.sv)
    [[ ${#files[@]} -eq 1 ]]
    top=${files[0]%.sv}
  else
    top=RiscvPipelined
    if [[ $folder == rv32i_unpipelined ]]; then top=RiscvFetchExecute; fi
    flags="dfflibmap -liberty $ASAP7_LIB"
    clean="opt_clean -purge"
  fi
  log="$out/${folder##*/}.log"
  yosys -p "
    read_verilog -sv *.sv
    hierarchy -check -top $top
    synth -top $top -flatten
    $flags
    abc -liberty $ASAP7_LIB -constr $PD/load.constr
    $clean
    stat -liberty $ASAP7_LIB
  " > "$log" 2>&1 || { tail -6 "$log";exit 1; }
  echo "$folder"
  grep -E 'Delay =|Chip area for module|Number of cells:' "$log" |tail -3
  )
done
