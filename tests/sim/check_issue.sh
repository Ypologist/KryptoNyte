#!/usr/bin/env bash
# Run from any directory. Full external RV32I suite plus directed regressions.
set -euo pipefail
cd "$(dirname "$0")/../.."
project=rtl/DuoIssueNyte/rv32i
out="$project/target"
export PATH="${RISCV_TOOLCHAIN_ROOT:-$PWD/.venv/tools/riscv}/bin:$PATH"
(cd "$project" && sbt clean test)
for fixture in pairs width_stress; do
  words=10
  if [[ $fixture == width_stress ]]; then words=12; fi
  "${RISCV_TOOLCHAIN_PREFIX:-riscv64-unknown-elf-}gcc" -nostdlib -march=rv32i -mabi=ilp32 \
    -mno-relax -T tests/riscof/zeronyte/env/link.ld "$project/src/test/resources/$fixture.S" -o "$out/$fixture.elf"
  timeout 30 spike --isa=rv32i --log-commits "--log=$out/$fixture.spike" "+signature=$out/$fixture.ref" +signature-granularity=4 "$out/$fixture.elf"
  [[ $(wc -l < "$out/$fixture.ref") == "$words" ]]
done
for target in singleissue duoissuenyte issue3 issue4; do
  case $target in
    singleissue) width=1; top=RiscvSingleIssue ;;
    duoissuenyte) width=2; top=RiscvSuperscalar2Way ;;
    issue3|issue4) width=${target#issue}; top=RiscvSuperscalar${width}Way ;;
  esac
  tests/run_riscv_conformance_tests.sh --processor "$target"
  rtl="$project/generated/$width"
  verilator --lint-only -I"$rtl" --top-module "$top" "$rtl/$top.sv"
  for fixture in pairs width_stress; do
    "tests/sim/build/issue${width}_sim" --elf "$out/$fixture.elf" \
      --signature "$out/$fixture.$width" --trace "$out/$fixture.$width.trace"
    cmp "$out/$fixture.ref" "$out/$fixture.$width"
    python3 tests/riscof/issue_trace.py "$out/$fixture.$width.trace" "$out/$fixture.spike" "$out/$fixture.elf"
    cut -d ' ' -f3- "$out/$fixture.$width.trace" > "$out/$fixture.$width.order"
    cmp "$out/$fixture.1.order" "$out/$fixture.$width.order"
  done
  # Confirm the stress case retired a full group at this width.
  awk -v slot="$((width - 1))" 'NR > 1 && $2 == slot { seen=1 } END { exit !seen }' "$out/width_stress.$width.trace"
  # Compare all retired PCs, instructions and register writes through tohost.
  suite="tests/output/conformance/$target"
  while IFS= read -r trace; do
    other="tests/output/conformance/singleissue/${trace#"$suite/"}"
    cut -d ' ' -f3- "$trace" > "$out/current.order"
    cut -d ' ' -f3- "$other" > "$out/single.order"
    cmp "$out/single.order" "$out/current.order" || { echo "Mismatch in $trace" >&2; exit 1; }
  done < <(find "$suite" -path '*/dut/retirement.trace' | sort)
  echo "$target passed directed ELF, RV32I, lint and retirement comparison"
done
