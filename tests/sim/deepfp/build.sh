#!/usr/bin/env bash
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
sim=$(dirname "$here")
rtl="$sim/../../rtl/DeepNyte/rv32i/generated/fp"
obj="$sim/build/deepfp_obj"
mkdir -p "$obj"
checks=(--assert -I"$rtl/verification" -I"$rtl/verification/assert"
        "$rtl/verification/assert/layers-DeepNyteFp-Verification-Assert.sv")
verilator --lint-only --top-module DeepNyteFp -I"$rtl" "$rtl/DeepNyteFp.sv" "${checks[@]}"
verilator --cc --build -j 4 -MAKEFLAGS "OPT_FAST=-O3" --top-module DeepNyteFp \
  --prefix VScalar -I"$rtl" --Mdir "$obj" "$rtl/DeepNyteFp.sv" "${checks[@]}" \
  -CFLAGS "-std=c++17 -DISSUE_WIDTH=4 -DSPECULATIVE -DREGISTERED_RECOVERY -DDEEP_FP" \
  --exe "$sim/issue_sim.cpp" "$sim/elf_loader.cpp" "$sim/memory.cpp"
cp "$obj/VScalar" "$obj/deepfp_sim"
mv "$obj/deepfp_sim" "$sim/build/"
