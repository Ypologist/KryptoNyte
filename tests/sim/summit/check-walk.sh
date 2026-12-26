#!/usr/bin/env bash
set -euo pipefail
sim=$(cd "$(dirname "$0")" && pwd)
cd "$sim/../../../rtl/SummitNyte/rv64gc"
python3 prepare.py
if [[ ${ELABORATE:-1} != 0 ]];then sbt 'runMain scabook.riscv.GenerateSummit terrace-walk';fi
build=$PWD/build/terrace-walk
mkdir -p "$build"
cd generated/terrace-walk
args=(--assert --top-module TerraceMmu -I. -Iverification -Iverification/assert TerraceMmu.sv
      verification/assert/layers-TerraceMmu-Verification-Assert.sv)
verilator --lint-only "${args[@]}"
verilator --cc --exe --build -j "${JOBS:-2}" -O3 -CFLAGS "-std=c++17" \
   --Mdir "$build" "${args[@]}" "$sim/terrace-walk.cpp"
"$build/VTerraceMmu"
