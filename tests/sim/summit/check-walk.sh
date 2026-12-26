#!/usr/bin/env bash
set -euo pipefail
sim=$(cd "$(dirname "$0")" && pwd)
cd "$sim/../../../rtl/SummitNyte/rv64gc"
core=terrace-walk;flags=""
case "${1:-sv39}" in
 sv39) ;;
 sv48) core=terrace48-walk;flags="-DSV48" ;;
 *) echo "usage: check-walk.sh [sv39|sv48]" >&2;exit 2 ;;
esac
python3 prepare.py
if [[ ${ELABORATE:-1} != 0 ]];then sbt "runMain scabook.riscv.GenerateSummit $core" 'runMain scabook.riscv.GenerateSummit terrace';fi
build=$PWD/build/$core
cache="$build/slice"
mkdir -p "$cache"
(
 cd generated/terrace
 args=(--assert --top-module TerraceSlice -I. -Iverification -Iverification/assert TerraceSlice.sv
       verification/assert/layers-TerraceSlice-Verification-Assert.sv)
 verilator --lint-only "${args[@]}"
 verilator --cc --build -j "${JOBS:-2}" -O3 --Mdir "$cache" "${args[@]}"
)
cd "generated/$core"
args=(--assert --top-module TerraceMmu -I. -Iverification -Iverification/assert TerraceMmu.sv
      verification/assert/layers-TerraceMmu-Verification-Assert.sv)
verilator --lint-only "${args[@]}"
verilator --cc --exe --build -j "${JOBS:-2}" -O3 -CFLAGS "$flags -std=c++17 -DTERRACE_CORES=1 -I$cache" \
   --Mdir "$build" "${args[@]}" "$sim/terrace-walk.cpp" "$cache/VTerraceSlice__ALL.a"
"$build/VTerraceMmu"
