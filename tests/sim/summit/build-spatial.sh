#!/usr/bin/env bash
set -euo pipefail
sim=$(cd "$(dirname "$0")" && pwd)
cd "$sim/../../../rtl/SummitNyte/rv64gc"
cfg=${1:-spatial}
banks=8
records=16
case "$cfg" in
  spatial|twin|guarded-twin|read-pair-twin|crest-twin|crest-twin-meter) h=2 ;;
  hierarchy|read-pair) h=1 ;;
  four-banks) h=1; banks=4 ;;
  one-record) h=1; records=8 ;;
  *) exit 2 ;;
esac
python3 prepare.py
flags=""
if [[ $cfg == crest-twin ]]; then flags="-DPACKED"; fi
if [[ $cfg == crest-twin-meter ]]; then flags="-DPACKED -DDEMAND_METER"; fi
if [[ ${ELABORATE:-1} != 0 ]]; then sbt "runMain scabook.riscv.GenerateSummit $cfg"; fi
build=$PWD/build/$cfg
mkdir -p "$build"
cd "generated/$cfg"
args=(--assert --top-module Spatial -I. -Iverification -Iverification/assert Spatial.sv
  verification/assert/layers-Spatial-Verification-Assert.sv)
verilator --lint-only "${args[@]}"
verilator --cc --exe --build -j "${JOBS:-4}" -O3 -CFLAGS "$flags -DTHREADS=$h -DBANKS=$banks -DRECORDS=$records -std=c++17" \
  -MAKEFLAGS "OPT_FAST=-O2" --output-split 8000 --Mdir "$build" "${args[@]}" "$sim/spatial.cpp"
