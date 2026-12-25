#!/usr/bin/env bash
set -euo pipefail
sim=$(cd "$(dirname "$0")" && pwd)
cd "$sim/../../../rtl/SummitNyte/rv64gc"
python3 prepare.py
sbt 'runMain scabook.riscv.GenerateSummit hart'
mkdir -p build/hart
args=(--top-module SummitHart -Igenerated/hart generated/hart/SummitHart.sv)
verilator --lint-only "${args[@]}"
verilator --cc --exe --build -j "${JOBS:-4}" -O3 -CFLAGS "-O3 -std=c++17" \
  --Mdir "$PWD/build/hart" "${args[@]}" "$sim/main.cpp"
