#!/usr/bin/env bash
set -euo pipefail
sim=$(cd "$(dirname "$0")" && pwd)
cd "$sim/../../../rtl/SummitNyte/rv64gc"
cfg=${1:-wide}
case "$cfg" in small|wide|large|six|flight|paired|guarded|split|crest4|crest8) ;; *) exit 2 ;; esac
python3 prepare.py
if [[ ${ELABORATE:-1} != 0 ]]; then sbt "runMain scabook.riscv.GenerateSummit $cfg"; fi
build=$PWD/build/$cfg
mkdir -p "$build"
cd "generated/$cfg"
args=(--assert --top-module SummitSystem -I. -Iverification -Iverification/assert SummitSystem.sv
  verification/assert/layers-SummitSystem-Verification-Assert.sv)
verilator --lint-only "${args[@]}"
flags="-DPARALLEL -std=c++17"
if [[ $cfg == crest* ]]; then flags+=" -DPACKED -DPAIRED -DSUMMIT_LANES=${cfg#crest}"; fi
if [[ $cfg == split ]]; then flags+=" -DSPLIT"; fi
if [[ $cfg == paired || $cfg == split ]]; then flags+=" -DPAIRED"; fi
verilator --cc --exe --build -j "${JOBS:-4}" -O3 -CFLAGS "$flags" \
  -MAKEFLAGS "OPT_FAST=-O2" --output-split 8000 --Mdir "$build" "${args[@]}" "$sim/main.cpp"
