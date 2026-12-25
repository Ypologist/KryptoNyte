#!/usr/bin/env bash
# Usage: route.sh <map-directory> <separate physical scratch directory>
set -euo pipefail
: "${ASAP7_LIB:?set the TT Liberty path}"
: "${ORFS:?set the ASAP7 platform path}"
here=$(cd "$(dirname "$0")" && pwd)
map=$(cd "$1" && pwd)
(cd "$map" && sha256sum -c netlist.sha256)
mkdir -p "$2"
cd "$2"
if [[ -e route.log || -e tied.v ]]; then
  echo "Use a separate physical output directory" >&2
  exit 2
fi
export TOP NETLIST
TOP=$(cat "$map/top")
# Replace constants only for physical implementation. A logic 0 is not a supply net.
yosys -p "
  read_verilog \"$map/netlist.v\"
  hierarchy -top $TOP
  hilomap -hicell TIEHIx1_ASAP7_75t_R H -locell TIELOx1_ASAP7_75t_R L
  write_verilog -noattr -simple-lhs -noexpr -nodec tied.v
" > tie.log 2>&1
NETLIST=tied.v
openroad -threads "${THREADS:-3}" -no_init -exit "$here/route.tcl" > route.log 2>&1
if [[ ${GLOBAL_ONLY:-0} == 1 ]]; then
  grep -q 'GLOBAL done' route.log
else
  grep -q 'ROUTED connected' route.log
  grep -q 'EXTRACTED done' route.log
  test -s routed.spef
  test -f route.drc
  openroad -threads 1 -no_init -exit "$here/verify_route.tcl" > reload.log 2>&1
  grep -q '^RELOAD done' reload.log
  wc -c route.drc annotated.rpt
  head -4 reload.annotation
fi
grep -E 'STAGE |^Design area|^worst slack|^tns max' route.log
