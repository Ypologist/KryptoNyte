#!/usr/bin/env bash
# Keep the same linked programs and external wait schedules on both D7 designs.
set -euo pipefail
cd "$(dirname "$0")/../.."
out=${1:?Usage: check_indexed.sh <scratch-directory>}
mkdir -p "$out"
export PATH="${RISCV_TOOLCHAIN_ROOT:-$PWD/.venv/tools/riscv}/bin:$PATH"
export D7_CALL_COUNTS=1
for name in index_stream index_chain index_edges; do
  p="$out/$name"
  src="rtl/DeepNyte/rv32i/src/test/resources/$name.S"
  # An implicit temporary object's random basename leaks into the ELF
  # FILE symbol. Name it explicitly so whole-file digests reproduce.
  cc=("${RISCV_TOOLCHAIN_PREFIX:-riscv64-unknown-elf-}gcc" -march=rv32i -mabi=ilp32 -mno-relax)
  "${cc[@]}" -c "$src" -o "$p.o"
  "${cc[@]}" -nostdlib -T tests/riscof/zeronyte/env/link.ld "$p.o" -o "$p.elf"
  timeout 30 spike --isa=rv32i --log-commits --log="$p.spike" \
    "+signature=$p.ref" +signature-granularity=4 "$p.elf"
  for wait in 0 6; do
    for model in drain indexed; do
      f="$p.$wait.$model"
      "tests/sim/build/${model}_sim" --elf "$p.elf" --wait-cycles "$wait" \
        --signature "$f.sig" --trace "$f.trace" --execution "$f.exec" --log "$f.log"
      cmp "$p.ref" "$f.sig"
      python3 tests/riscof/issue_trace.py "$f.trace" "$p.spike" "$p.elf"
    done
  done
done
python3 -B tests/sim/issue_study/check_indexed.py "$out"
