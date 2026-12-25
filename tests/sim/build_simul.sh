#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../.."
n=$1
[[ $n == 1 || $n == 2 || $n == 4 ]]
project=rtl/SimulNyte/rv32i
(cd "$project" && sbt "runMain scabook.riscv.GenerateSimul $n")
rtl="$PWD/$project/generated/simul$n"
sim="$PWD/tests/sim"
obj="$sim/build/simul$n-obj"
mkdir -p "$obj"
verilator --lint-only --top-module RiscvSimul -I"$rtl" "$rtl/RiscvSimul.sv"
verilator --cc --build -j 4 -MAKEFLAGS "OPT_FAST=-O3" \
  --top-module RiscvSimul --prefix VSimul -I"$rtl" --Mdir "$obj" \
  "$rtl/RiscvSimul.sv" -CFLAGS "-std=c++17 -DHARTS=$n" -LDFLAGS "-lcrypto" \
  --exe "$sim/simul.cpp" "$sim/elf_loader.cpp" "$sim/memory.cpp"
cp "$obj/VSimul" "$sim/build/simul${n}_sim"
