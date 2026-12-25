#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
REPO_ROOT=$(cd "$SCRIPT_DIR/../.." && pwd)

cd "$REPO_ROOT"

SIM_DIR="$REPO_ROOT/tests/sim"
BUILD_DIR="$SIM_DIR/build"
top=ZeroNyteRV32ICoreWithCache
name=zeronyte_cache_sim
OBJ_DIR="$BUILD_DIR/obj_dir_cache"
if [[ ${ZMMUL:-0} == 1 ]]; then
  top=ZeroNyteRV32IZmmulCoreWithCache
  name=zeronyte_zmmul_cache_sim
  OBJ_DIR="$BUILD_DIR/obj_dir_zmmul_cache"
fi

mkdir -p "$BUILD_DIR"
rm -rf "$OBJ_DIR"
mkdir -p "$OBJ_DIR"

VERILOG_TOP="rtl/generators/generated_sim/verilog_hierarchical_timed/$top.v"
if [[ ! -f "$VERILOG_TOP" ]]; then
  echo "Expected RTL at $VERILOG_TOP. Regenerate with 'sbt generateRTL' from rtl/." >&2
  exit 1
fi

verilator -cc "$VERILOG_TOP" \
  --top-module "$top" --prefix VZeroNyteRV32ICoreWithCache \
  --Mdir "$OBJ_DIR" \
  --timescale-override 1ns/1ns \
  --trace \
  --Wno-UNOPTFLAT \
  --build -j "${VERILATOR_JOBS:-3}" \
  -CFLAGS "-O2 -std=c++17" \
  -LDFLAGS "-O2" \
  --exe \
    "$SIM_DIR/zeronyte_cache_sim.cpp" \
    "$SIM_DIR/elf_loader.cpp" \
    "$SIM_DIR/memory.cpp"

cp "$OBJ_DIR/VZeroNyteRV32ICoreWithCache" "$BUILD_DIR/$name"
chmod +x "$BUILD_DIR/$name"

echo "Built simulator at $BUILD_DIR/$name"
