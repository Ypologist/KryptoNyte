#!/usr/bin/env bash
set -euo pipefail
sim=$(cd "$(dirname "$0")" && pwd)
cd "$sim/../../../rtl/SummitNyte/rv64gc"
python3 prepare.py
if [[ ${ELABORATE:-1} != 0 ]];then sbt 'runMain scabook.riscv.GenerateSummit terrace-walk' 'runMain scabook.riscv.GenerateSummit terrace';fi
build=$PWD/build/terrace-walk
cache="$build/slice"
mkdir -p "$cache"
(
 cd generated/terrace
 args=(--assert --top-module TerraceSlice -I. -Iverification -Iverification/assert TerraceSlice.sv
       verification/assert/layers-TerraceSlice-Verification-Assert.sv)
 verilator --lint-only "${args[@]}"
 verilator --cc --build -j "${JOBS:-2}" -O3 --Mdir "$cache" "${args[@]}"
)
cd generated/terrace-walk
args=(--assert --top-module TerraceMmu -I. -Iverification -Iverification/assert TerraceMmu.sv
      verification/assert/layers-TerraceMmu-Verification-Assert.sv)
verilator --lint-only "${args[@]}"
verilator --cc --exe --build -j "${JOBS:-2}" -O3 -CFLAGS "-std=c++17 -DTERRACE_CORES=1 -I$cache" \
   --Mdir "$build" "${args[@]}" "$sim/terrace-walk.cpp" "$cache/VTerraceSlice__ALL.a"
"$build/VTerraceMmu"
