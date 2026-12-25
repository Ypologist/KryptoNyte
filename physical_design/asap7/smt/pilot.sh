#!/usr/bin/env bash
# Usage after build_simul.sh and map.sh/sta.sh: pilot.sh new-power-directory
# Keep the same simulator archives, RTL and mapped netlist throughout.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
: "$ASAP7_OUT" "$ASAP7_LIB" "$BOOK"
study="$here/../../../tests/sim/build/study"
mkdir "$1"
cd "$1"
out=$PWD
{
  git -C "$here" rev-parse HEAD
  sta -version
  yosys -V
  verilator --version
  g++ -dumpfullversion
  python3 --version
  sha256sum "$here"/{graph.py,capture.sh,replay.cpp,power.tcl,pilot.sh}
} > tools.txt
check_hash() {
  printf '%s  %s\n' "$1" "$2" | sha256sum -c -
}
check_hash 86f53ce9a8ab73857f4020a5db7dd82694bef2162572c432ecda7c27e22ad0fa "$ASAP7_LIB"
check_hash b2d293ce1f9c63b60ed7755a1d801ca62afac99a8408a048b3b58cca7e3184f9 "$here/../core.sdc"
check_hash 3d11ce607173367ab161ef3cd77eedecf33e65dca1fd8790adffb96a2172d467 "$BOOK/src/test/resources/benchmark/rv32i_bench.bin"
check_hash 064c38a4746f9211e37425c78f24fd01464df5f02a34956c9eb043c3942280d3 "$study/dhrystone.bin"
g++ -std=c++17 -Wall -Wextra -O3 "$here/replay.cpp" -o replay
for n in 1 2 4; do
  export MAPPED="$ASAP7_OUT/simul$n"
  mkdir "$out/simul$n"
  cd "$out/simul$n"
  (cd "$MAPPED" && sha256sum -c netlist.sha256)
  (cd "$here/../../../rtl/SimulNyte/rv32i/generated/simul$n" &&
    sha256sum -c "$MAPPED/rtl.sha256")
  yosys -Q -p "read_verilog $MAPPED/netlist.v; write_json gates.json" > yosys.log
  python3 "$here/graph.py" "$MAPPED"
  for name in rv32i_bench dhrystone; do
    if [[ $name == rv32i_bench ]]; then
      image="$BOOK/src/test/resources/benchmark/rv32i_bench.bin"
      tohost=2147487744
    else
      image="$study/dhrystone.bin"
      tohost=2147745792
    fi
    mkdir "$name"
    (
      cd "$name"
      ln -s ../graph.txt ../capture.h .
      bash "$here/capture.sh" "$n" "$image" "$tohost"
      "$out/replay" | tee replay.log
      sta -threads 2 -no_init -exit "$here/power.tcl" > power.log 2>&1
      grep '^Power complete' power.log
      grep '^Total ' power.log
    )
  done
done
