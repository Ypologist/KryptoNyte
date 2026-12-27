#!/usr/bin/env bash
# Each Verilated slice and the hart run on the same simulated clock. Compile
# the repeated slice once. The driver only routes requests and external RAM.
set -euo pipefail
sim=$(cd "$(dirname "$0")" && pwd)
cd "$sim/../../../rtl/SummitNyte/rv64gc"
core=${1:-terrace8}; bank=${2:-terrace}
flags="-DTERRACE -std=c++17"
driver=main.cpp
case "$core" in
 terrace4|terrace8) top=SummitSystem;flags+=" -DPARALLEL -DPACKED -DPAIRED -DSUMMIT_LANES=${core#terrace}" ;;
 terrace-hart|terrace48-hart) top=SummitHart ;;
 confluence) top=Confluence; driver=confluence.cpp; [[ "$bank" = terrace ]] || exit 2 ;;
 relay) top=Confluence; driver=confluence.cpp; flags+=" -DRELAY"; [[ "$bank" = terrace ]] || exit 2 ;;
 atlas10|brook10|shoal10|inlet10|estuary10|basin10|rapids10|rapids10x4|horizon10|delta10|cove10|cove10x6|harbor10|fjord10|cairn10)
   [[ "$core" != fjord10 && "$core" != cairn10 ]] || flags+=" -DFJORD"
   [[ "$core" != cairn10 ]] || flags+=" -DCAIRN"
   if [[ "$core" = harbor10 || "$core" = fjord10 || "$core" = cairn10 ]];then flags+=" -DINLET -DESTUARY -DBASIN -DRAPIDS=2 -DHORIZON"
   elif [[ "$core" = horizon10 || "$core" = delta10 || "$core" = cove10 || "$core" = cove10x6 ]];then flags+=" -DINLET -DESTUARY -DBASIN -DRAPIDS=4 -DHORIZON"
   elif [[ "$core" = rapids10 ]];then flags+=" -DINLET -DESTUARY -DBASIN -DRAPIDS=2"
   elif [[ "$core" = rapids10x4 ]];then flags+=" -DINLET -DESTUARY -DBASIN -DRAPIDS=4"
   elif [[ "$core" = basin10 ]];then flags+=" -DINLET -DESTUARY -DBASIN"
   elif [[ "$core" = estuary10 ]];then flags+=" -DINLET -DESTUARY"
   elif [[ "$core" = inlet10 ]];then flags+=" -DINLET";fi
   [[ "$core" = brook10 ]] || flags+=" -DATLAS";top=Confluence; driver=confluence.cpp; flags+=" -DRELAY -DFOLD -DGROVE -DREACH=10 -DWEAVE -DTIDE -DBROOK"; [[ "$bank" = terrace-metered ]] || exit 2 ;;
 tide10) top=Confluence; driver=confluence.cpp; flags+=" -DRELAY -DFOLD -DGROVE -DREACH=10 -DWEAVE -DTIDE"; [[ "$bank" = terrace ]] || exit 2 ;;
 weave10) top=Confluence; driver=confluence.cpp; flags+=" -DRELAY -DFOLD -DGROVE -DREACH=10 -DWEAVE"; [[ "$bank" = terrace ]] || exit 2 ;;
 reach8|reach10) top=Confluence; driver=confluence.cpp; flags+=" -DRELAY -DFOLD -DGROVE -DREACH=${core#reach}"; [[ "$bank" = terrace ]] || exit 2 ;;
 grove) top=Confluence; driver=confluence.cpp; flags+=" -DRELAY -DFOLD -DGROVE"; [[ "$bank" = terrace ]] || exit 2 ;;
 fold) top=Confluence; driver=confluence.cpp; flags+=" -DRELAY -DFOLD"; [[ "$bank" = terrace ]] || exit 2 ;;
 *) exit 2 ;;
esac
case "$bank" in
 terrace-metered) [[ "$core" = brook10 || "$core" = atlas10 || "$core" = shoal10 || "$core" = inlet10 || "$core" = estuary10 || "$core" = basin10 || "$core" = rapids10 || "$core" = rapids10x4 || "$core" = horizon10 || "$core" = delta10 || "$core" = cove10 || "$core" = cove10x6 || "$core" = harbor10 || "$core" = fjord10 || "$core" = cairn10 ]] || exit 2;flags+=" -DTERRACE_CORES=1" ;;
 terrace|terrace-small|terrace-narrow|terrace-three) flags+=" -DTERRACE_CORES=1" ;;
 terrace-pair) flags+=" -DTERRACE_CORES=2" ;;
 terrace-half) flags+=" -DTERRACE_CORES=1 -DTERRACE_BANKS=4 -DTERRACE_LINE=32 -DTERRACE_MAXREAD=1" ;;
 *) exit 2 ;;
esac
python3 prepare.py
if [[ ${ELABORATE:-1} != 0 ]];then
 sbt "runMain scabook.riscv.GenerateSummit $bank" "runMain scabook.riscv.GenerateSummit $core"
fi
gen="$PWD/generated"
cache="$PWD/build/$bank"; build="$PWD/build/$core"
mkdir -p "$cache" "$build"
function lint_top() {
 args=(--assert --top-module "$1" -I. -Iverification -Iverification/assert "$1.sv"
      "verification/assert/layers-$1-Verification-Assert.sv")
 verilator --lint-only "${args[@]}"
}
cd "$gen/$bank"
lint_top TerraceSlice
verilator --cc --build -j "${JOBS:-4}" -O3 -MAKEFLAGS "OPT_FAST=-O2" --Mdir "$cache" "${args[@]}"
cd "$gen/$core"
lint_top "$top"
# A distinct directory isolates the platform flags for each cache geometry.
build="$build/$bank"
mkdir -p "$build"
verilator --cc --exe -j "${JOBS:-4}" -O3 -CFLAGS "$flags -I$cache" \
  --output-split 8000 --Mdir "$build" "${args[@]}" "$sim/$driver" "$cache/VTerraceSlice__ALL.a"
make -C "$build" -f "V$top.mk" -j "${JOBS:-4}" OPT_FAST=-O2 "V${top}__ALL.a"
make -C "$build" -f "V$top.mk" -j "${JOBS:-4}" OPT_FAST=-O2 "V$top"
