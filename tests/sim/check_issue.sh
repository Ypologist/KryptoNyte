#!/usr/bin/env bash
# Run from any directory. Full external RV32I suite plus directed regressions.
set -euo pipefail
cd "$(dirname "$0")/../.."
project=rtl/DuoIssueNyte/rv32i
out="$project/target"
export PATH="${RISCV_TOOLCHAIN_ROOT:-$PWD/.venv/tools/riscv}/bin:$PATH"
targets=(singleissue duoissuenyte issue3 issue4)
if [[ ${1:-} == staged || ${1:-} == cycle ]]; then
  targets=("$1")
  (cd "$project" && sbt test)
elif [[ $# == 0 ]]; then
  (cd "$project" && sbt clean test)
else
  echo "Usage: check_issue.sh [staged|cycle]" >&2
  exit 2
fi
for fixture in pairs width_stress; do
  words=10
  if [[ $fixture == width_stress ]]; then words=12; fi
  "${RISCV_TOOLCHAIN_PREFIX:-riscv64-unknown-elf-}gcc" -nostdlib -march=rv32i -mabi=ilp32 \
    -mno-relax -T tests/riscof/zeronyte/env/link.ld "$project/src/test/resources/$fixture.S" -o "$out/$fixture.elf"
  timeout 30 spike --isa=rv32i --log-commits "--log=$out/$fixture.spike" "+signature=$out/$fixture.ref" +signature-granularity=4 "$out/$fixture.elf"
  [[ $(wc -l < "$out/$fixture.ref") == "$words" ]]
done
for target in "${targets[@]}"; do
  case $target in
    cycle) width=1; top=RiscvCycle ;;
    staged) width=1; top=RiscvStagedIssue ;;
    singleissue) width=1; top=RiscvSingleIssue ;;
    duoissuenyte) width=2; top=RiscvSuperscalar2Way ;;
    issue3|issue4) width=${target#issue}; top=RiscvSuperscalar${width}Way ;;
  esac
  tests/run_riscv_conformance_tests.sh --processor "$target"
  key=$width
  if [[ $target == staged || $target == cycle ]]; then key=$target; fi
  rtl="$project/generated/$key"
  sim="tests/sim/build/issue${key}_sim"
  verilator --lint-only -I"$rtl" --top-module "$top" "$rtl/$top.sv"
  for fixture in pairs width_stress; do
    "$sim" --elf "$out/$fixture.elf" \
      --signature "$out/$fixture.$key" --trace "$out/$fixture.$key.trace"
    cmp "$out/$fixture.ref" "$out/$fixture.$key"
    python3 tests/riscof/issue_trace.py "$out/$fixture.$key.trace" "$out/$fixture.spike" "$out/$fixture.elf"
    cut -d ' ' -f3- "$out/$fixture.$key.trace" > "$out/$fixture.$key.order"
    if [[ $target == staged || $target == cycle ]]; then
      "$sim" --elf "$out/$fixture.elf" --wait-cycles 6 \
        --signature "$out/$fixture.wait.sig" --trace "$out/$fixture.wait.trace"
      cmp "$out/$fixture.ref" "$out/$fixture.wait.sig"
      python3 tests/riscof/issue_trace.py "$out/$fixture.wait.trace" "$out/$fixture.spike" "$out/$fixture.elf"
    else
      cmp "$out/$fixture.1.order" "$out/$fixture.$key.order"
    fi
  done
  # Confirm the stress case retired a full group at this width.
  awk -v slot="$((width - 1))" 'NR > 1 && $2 == slot { seen=1 } END { exit !seen }' "$out/width_stress.$key.trace"
  # Compare all retired PCs, instructions and register writes through tohost.
  suite="tests/output/conformance/$target"
  if [[ $target == staged || $target == cycle ]]; then
    count=0
    while IFS= read -r elf; do
      dut=$(dirname "$elf")
      "$sim" --elf "$elf" --wait-cycles 6 --signature "$dut/wait.sig" --trace "$dut/wait.trace"
      cmp "$dut/../ref/Reference-Spike.signature" "$dut/wait.sig"
      python3 tests/riscof/issue_trace.py "$dut/wait.trace" "$dut/../ref/spike.log" "$elf"
      count=$((count + 1))
    done < <(find "$suite" -path '*/dut/test.elf' | sort)
    [[ $count == 40 ]]
    echo "Verified $count $target architectural programs with memory waits"
    continue
  fi
  while IFS= read -r trace; do
    other="tests/output/conformance/singleissue/${trace#"$suite/"}"
    cut -d ' ' -f3- "$trace" > "$out/current.order"
    cut -d ' ' -f3- "$other" > "$out/single.order"
    cmp "$out/single.order" "$out/current.order" || { echo "Mismatch in $trace" >&2; exit 1; }
  done < <(find "$suite" -path '*/dut/retirement.trace' | sort)
  echo "$target passed directed ELF, RV32I, lint and retirement comparison"
done
