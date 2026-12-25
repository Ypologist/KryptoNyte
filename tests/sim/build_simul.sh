#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../.."
n=$1
mode=${2:-simul}
[[ $# -le 2 && ( $mode == simul || $mode == solo ) ]]
extra=
if [[ $mode == solo ]]; then extra=" solo"; fi
[[ $n == 1 || $n == 2 || $n == 4 ]]
project=rtl/SimulNyte/rv32i
subdir=
suffix=
if [[ ${ZMMUL:-0} == 1 ]]; then
  extra+=" zmmul"
  subdir=zmmul/
  suffix=z
fi
(cd "$project" && sbt "runMain scabook.riscv.GenerateSimul $n$extra")
rtl="$PWD/$project/generated/$subdir$mode$n"
mode+="$suffix"
sim="$PWD/tests/sim"
obj="$sim/build/$mode$n-obj"
mkdir -p "$obj"
verilator --lint-only --top-module RiscvSimul -I"$rtl" "$rtl/RiscvSimul.sv"
verilator --cc --build -j 4 -MAKEFLAGS "OPT_FAST=-O3" \
  --top-module RiscvSimul --prefix VSimul -I"$rtl" --Mdir "$obj" \
  "$rtl/RiscvSimul.sv" -CFLAGS "-std=c++17 -DHARTS=$n" -LDFLAGS "-lcrypto" \
  --exe "$sim/simul.cpp" "$sim/elf_loader.cpp" "$sim/memory.cpp"
cp "$obj/VSimul" "$sim/build/$mode${n}_sim"
