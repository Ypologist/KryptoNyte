#!/usr/bin/env bash
# Build a single element independently of the full machine and check all
# active output ports on every edge against the same Spike corpus.
set -euo pipefail
sim=$(cd "$(dirname "$0")" && pwd)
cd "$sim/../../../rtl/SummitNyte/rv64gc"
python3 prepare.py
if [[ ${ELABORATE:-1} != 0 ]];then sbt 'runMain scabook.riscv.GenerateSummit shoal-element';fi
out="$PWD/build/shoal-element"
mkdir -p "$out"
cd generated/shoal-element
args=(--assert --top-module ShoalElement -I. -Iverification -Iverification/assert
      ShoalElement.sv verification/assert/layers-ShoalElement-Verification-Assert.sv)
verilator --lint-only "${args[@]}"
verilator --cc --build --exe -O3 -j "${JOBS:-2}" --Mdir "$out" -CFLAGS "-std=c++17" \
    "${args[@]}" "$sim/shoal.cpp"
if [[ ${BUILD_ONLY:-0} = 0 ]];then
  python3 -B "$sim/shoal-cases.py" "$out/cases"
  "$out/VShoalElement" "$out/cases/ops.txt"
fi
