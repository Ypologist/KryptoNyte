#!/usr/bin/env bash
# Full strict-RV32I gate, followed by variable-latency execution tests.
set -euo pipefail
cd "$(dirname "$0")/../.."
core=rtl/ReorderNyte/rv32i
out="$core/target"
export PATH="${RISCV_TOOLCHAIN_ROOT:-$PWD/.venv/tools/riscv}/bin:$PATH"
(cd "$core" && sbt clean test)
tests/run_riscv_conformance_tests.sh --processor reordernyte
verilator --lint-only -I"$core/generated" --top-module RiscvOutOfOrder "$core/generated/RiscvOutOfOrder.sv"
for fixture in pairs width_stress rob_wrap; do
  src=rtl/DuoIssueNyte/rv32i/src/test/resources
  if [[ $fixture == rob_wrap ]]; then src="$core/src/test/resources"; fi
  "${RISCV_TOOLCHAIN_PREFIX:-riscv64-unknown-elf-}gcc" -nostdlib -march=rv32i -mabi=ilp32 -mno-relax \
    -T tests/riscof/zeronyte/env/link.ld "$src/$fixture.S" -o "$out/$fixture.elf"
  timeout 30 spike --isa=rv32i --log-commits "--log=$out/$fixture.spike" \
    "+signature=$out/$fixture.ref" +signature-granularity=4 "$out/$fixture.elf"
  for delay in 0 6; do
    run="$out/$fixture.$delay"
    tests/sim/build/reorder_sim --elf "$out/$fixture.elf" --signature "$run.sig" \
      --trace "$run.trace" --execution "$run.exec" --wait-cycles "$delay"
    cmp "$out/$fixture.ref" "$run.sig"
    python3 tests/riscof/issue_trace.py "$run.trace" "$out/$fixture.spike" "$out/$fixture.elf"
  done
done
# Two younger instructions must pass the waiting load consumer. No commit
# is legal during backpressure, even for already completed younger entries.
awk '$7=="wait" { if ($8!="-") exit 1; bypass += $6 } END { if (bypass < 2) exit 1 }' \
  "$out/rob_wrap.6.exec"
echo "ReorderNyte passed RTL, lint, RISCOF, ELF and out-of-order execution checks"
