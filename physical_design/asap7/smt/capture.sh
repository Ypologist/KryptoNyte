#!/usr/bin/env bash
# In a scratch directory with graph.py's capture.h, use the same
# Verilated DUT to rerun a Chapter 19 batch with port sampling.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
sim="$here/../../../tests/sim"
n=$1
[[ $n == 1 || $n == 2 || $n == 4 ]]
obj="$sim/build/simul$n-obj"
inc=${VERILATOR_ROOT:-$(verilator -getenv VERILATOR_ROOT)}/include
g++ -std=c++17 -O3 -DSIMUL_ACTIVITY -DHARTS="$n" -I. -I"$obj" -I"$inc" -I"$inc/vltstd" \
  -pthread "$sim/simul.cpp" "$obj"/{elf_loader.o,memory.o,verilated.o,verilated_threads.o,VSimul__ALL.a} \
  -lcrypto -o capture
image=$2
tohost=$3
args=()
for ((h=0; h<n; ++h)); do args+=(--bin "$image" --tohost "$tohost"); done
./capture --out sampled "${args[@]}"
