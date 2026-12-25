#!/usr/bin/env bash
# Assemble once, compare the entire architectural retirement stream at each wait.
set -euo pipefail
cd "$(dirname "$0")/../../../.."
export PATH="${RISCV_TOOLCHAIN_ROOT:-$PWD/.venv/tools/riscv}/bin:$PATH"
out=${LSU_OUT:-rtl/DeepNyte/rv32i/target/lsu}
mkdir -p "$out"
here=tests/sim/issue_study/lsu
python3 "$here/gen_sustained.py" "$out/sustained_lsu.S" > "$out/program.txt"
cp rtl/DeepNyte/rv32i/src/test/resources/lsu_overlap.S "$out/"
for name in lsu_overlap sustained_lsu; do
  base="$out/$name"
  "${RISCV_TOOLCHAIN_PREFIX:-riscv64-unknown-elf-}gcc" -nostdlib -march=rv32i_zmmul -mabi=ilp32 -mno-relax \
    -T tests/riscof/zeronyte/env/link.ld "$base.S" -o "$base.elf"
  timeout 90 spike --isa=rv32i_zmmul --log-commits "--log=$base.spike" \
    "+signature=$base.ref" +signature-granularity=4 "$base.elf"
  if [[ "$name" == sustained_lsu ]]; then
    sed -n 's/^expected_signature=//p' "$out/program.txt" | tr ' ' '\n' > "$base.expected"
    cmp "$base.expected" "$base.ref"
  fi
  for cpu in "$@"; do
    sim="${LSU_BIN:-tests/sim/build}/${cpu}_sim"
    for wait in 0 6 19; do
      run="$base.$cpu.$wait"
      "$sim" --elf "$base.elf" --signature "$run.sig" --execution "$run.exec" \
        --wait-cycles "$wait" --trace "$run.trace" --log "$run.log"
      cmp "$base.ref" "$run.sig"
      python3 tests/riscof/issue_trace.py "$run.trace" "$base.spike" "$base.elf"
    done
    if [[ "$cpu" != mulflow ]]; then
      run="$base.$cpu.ordered"
      D7_ORDERED_ONLY=1 "$sim" --elf "$base.elf" --signature "$run.sig" \
        --trace "$run.trace" --log "$run.log"
      cmp "$base.ref" "$run.sig"
      python3 tests/riscof/issue_trace.py "$run.trace" "$base.spike" "$base.elf"
      grep -q 'ramHit=0 ramCommitted=0 ' "$run.log"
      if [[ "$name" == sustained_lsu ]]; then
        grep -Eq 'ramCommitted=[1-9][0-9]* ' "$base.$cpu.0.log"
      fi
    fi
  done
done
python3 "$here/spans.py" "$out" "$@"
