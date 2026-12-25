#!/usr/bin/env bash
set -euo pipefail
sim=$(cd "$(dirname "$0")" && pwd)
cd "$sim/../../../rtl/SummitNyte/rv64gc"
python3 prepare.py
cfg=${1:-protected}
case "$cfg" in protected|piped|flight-hart) ;; *) exit 2 ;; esac
sbt "runMain scabook.riscv.GenerateSummit $cfg"
build=$PWD/build/$cfg
mkdir -p "$build"
cd "generated/$cfg"
args=(--assert --top-module SummitHart -I. -Iverification -Iverification/assert SummitHart.sv
      verification/assert/layers-SummitHart-Verification-Assert.sv)
verilator --lint-only "${args[@]}"
verilator --cc --exe --build -j 4 -O3 -CFLAGS '-std=c++17' -MAKEFLAGS 'OPT_FAST=-O2' \
  --Mdir "$build" "${args[@]}" "$sim/main.cpp"
