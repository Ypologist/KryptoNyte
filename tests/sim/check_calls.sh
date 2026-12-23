#!/usr/bin/env bash
# Compare the same RV32I bytes on D7 and the same-packet fusion option.
set -euo pipefail
cd "$(dirname "$0")/../.."
out=${1:?Usage: check_calls.sh <scratch-directory>}
src=rtl/DeepNyte/rv32i/src/test/resources
link=tests/riscof/zeronyte/env/link.ld
mkdir -p "$out"
export D7_CALL_COUNTS=1
clang --target=riscv32 -march=rv32i -mabi=ilp32 -O1 -c "$src/calls.S" -o "$out/calls.o"
riscv64-unknown-elf-gcc -nostdlib -march=rv32i -mabi=ilp32 -mno-relax \
  -T "$link" "$src/link_pairs.S" -o "$out/pairs.elf"
for mode in no-relax relax; do
  ld.lld -m elf32lriscv --"$mode" -T "$link" "$out/calls.o" -o "$out/$mode.elf"
done
for name in pairs no-relax relax; do
  p="$out/$name"
  riscv64-unknown-elf-objdump -d "$p.elf" >"$p.dis"
  timeout 30 spike --isa=rv32i --log-commits --log="$p.spike" \
    "+signature=$p.ref" +signature-granularity=4 "$p.elf"
  for wait in 0 6; do
    for model in drain fusion fusion2; do
      f="$p.$wait.$model"
      "tests/sim/build/${model}_sim" --elf "$p.elf" --wait-cycles "$wait" \
        --signature "$f.sig" --trace "$f.trace" --execution "$f.exec" --log "$f.log"
      cmp "$p.ref" "$f.sig"
      python3 tests/riscof/issue_trace.py "$f.trace" "$p.spike" "$p.elf"
    done
  done
done
python3 tests/sim/issue_study/check_calls.py "$out"
