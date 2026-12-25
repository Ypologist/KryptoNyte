#!/usr/bin/env bash
set -euo pipefail
sim=$(cd "$(dirname "$0")" && pwd)
width=${ISSUE_WIDTH:-2}
case "$width" in
  1) top=RiscvSingleIssue ;;
  2|3|4) top=RiscvSuperscalar${width}Way ;;
  *) echo "Invalid ISSUE_WIDTH" >&2; exit 1 ;;
esac
rtl="$sim/../../rtl/DuoIssueNyte/rv32i/generated/$width"
obj="$sim/build/issue${width}_obj"
mkdir -p "$obj"
verilator --cc --build -j 4 --top-module "$top" --prefix VScalar -I"$rtl" \
  --Mdir "$obj" "$rtl/$top.sv" -CFLAGS "-std=c++17 -DISSUE_WIDTH=$width" \
  --exe "$sim/issue_sim.cpp" "$sim/elf_loader.cpp" "$sim/memory.cpp"
cp "$obj/VScalar" "$obj/issue${width}_sim"
mv "$obj/issue${width}_sim" "$sim/build/"
