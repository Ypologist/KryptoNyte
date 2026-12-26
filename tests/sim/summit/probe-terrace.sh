#!/usr/bin/env bash
# Elaborate and test a cache shape without rebuilding the processor.
set -euo pipefail
sim=$(cd "$(dirname "$0")" && pwd)
cd "$sim/../../../rtl/SummitNyte/rv64gc"
cfg=${1:-terrace}
flags="-std=c++17"
case "$cfg" in
  terrace|terrace-small|terrace-narrow|terrace-three) flags+=" -DTERRACE_CORES=1" ;;
  terrace-pair) flags+=" -DTERRACE_CORES=2" ;;
  terrace-half) flags+=" -DTERRACE_CORES=1 -DTERRACE_BANKS=4 -DTERRACE_LINE=32 -DTERRACE_MAXREAD=1" ;;
  *) exit 2 ;;
esac
build="${PROBE_ROOT:-$PWD/build/probes}/$cfg"
mkdir -p "$build"
python3 prepare.py
if [[ ${ELABORATE:-1} != 0 ]];then sbt "runMain scabook.riscv.GenerateSummit $cfg";fi
cd generated/"$cfg"
args=(--assert --top-module TerraceSlice -I. -Iverification -Iverification/assert TerraceSlice.sv
    verification/assert/layers-TerraceSlice-Verification-Assert.sv)
verilator --lint-only "${args[@]}"
verilator --cc --exe --build -j "${JOBS:-2}" -O3 -CFLAGS "$flags" -MAKEFLAGS "OPT_FAST=-O2" \
   --Mdir "$build" "${args[@]}" "$sim/terrace-probe.cpp"
"$build/VTerraceSlice"
