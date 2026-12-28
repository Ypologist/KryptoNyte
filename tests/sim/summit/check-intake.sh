#!/usr/bin/env bash
# Test the elaborated two-context, ten-decoder, 48-entry intake in isolation.
set -euo pipefail
sim=$(cd "$(dirname "$0")" && pwd)
src=$(cd "${1:?generated directory}" && pwd)
out=${2:?new output directory}
mkdir "$out"
out=$(cd "$out" && pwd)
cd "$src"
top=SharedDecode
args=(--assert --top-module "$top" -I. -Iverification -Iverification/assert "$top.sv"
      "verification/assert/layers-$top-Verification-Assert.sv")
verilator --lint-only "${args[@]}"
verilator --cc --exe --build -j "${JOBS:-1}" --output-split 8000 -O3 \
    -CFLAGS "-std=c++17" -MAKEFLAGS "OPT_FAST=-O2" --Mdir "$out" \
    "${args[@]}" "$sim/intake-test.cpp"
"$out/V$top"
