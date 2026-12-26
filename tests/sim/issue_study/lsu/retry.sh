#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../../../.."
cpu=${1:?pass a load anticipation preset}
sim=${LSU_BIN:-tests/sim/build}/${cpu}_sim
out=${LSU_OUT:-rtl/DeepNyte/rv32i/target/$cpu/retry}
mkdir -p "$out"
export PATH="${RISCV_TOOLCHAIN_ROOT:-$PWD/.venv/tools/riscv}/bin:$PATH"
: "${RISCV_TOOLCHAIN_PREFIX:=riscv64-unknown-elf-}"
"${RISCV_TOOLCHAIN_PREFIX}gcc" -nostdlib -march=rv32i_zmmul -mabi=ilp32 -mno-relax \
  -T "tests/riscof/zeronyte/env/link.ld" \
  "rtl/DeepNyte/rv32i/src/test/resources/load_retry.S" -o "$out/probe.elf"
spike --isa=rv32i_zmmul --log-commits --log="$out/probe.spike" \
  "+signature=$out/probe.ref" +signature-granularity=4 "$out/probe.elf"
for ordered in 0 1; do
  for wait in 0 6 19; do
    tag="wait${wait}.ordered${ordered}"
    if ((ordered)); then
      D7_ORDERED_ONLY=1 "$sim" --elf "$out/probe.elf" --signature "$out/$tag.sig" \
        --execution "$out/$tag.exec" --wait-cycles "$wait" --trace "$out/$tag.trace" --log "$out/$tag.log"
    else
      env -u D7_ORDERED_ONLY "$sim" --elf "$out/probe.elf" --signature "$out/$tag.sig" \
        --execution "$out/$tag.exec" --wait-cycles "$wait" --trace "$out/$tag.trace" --log "$out/$tag.log"
    fi
    cmp "$out/probe.ref" "$out/$tag.sig"
    python3 "tests/riscof/issue_trace.py" \
      "$out/$tag.trace" "$out/probe.spike" "$out/probe.elf"
  done
done
python3 tests/sim/issue_study/lsu/retry.py "$out"
