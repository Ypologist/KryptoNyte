#!/usr/bin/env bash
# Assemble once, compare the entire architectural retirement stream at each wait.
set -euo pipefail
cd "$(dirname "$0")/../../../.."
export PATH="${RISCV_TOOLCHAIN_ROOT:-$PWD/.venv/tools/riscv}/bin:$PATH"
out=${LSU_OUT:-rtl/DeepNyte/rv32i/target/cumulative}
mkdir -p "$out"
exercise() {
  local base=$1
  shift
  local options=()
  if [[ $base == */isolated ]]; then options=(-DISOLATE_READS); fi
  "${RISCV_TOOLCHAIN_PREFIX:-riscv64-unknown-elf-}gcc" "${options[@]}" -nostdlib -march=rv32i_zmmul -mabi=ilp32 -mno-relax \
    -T tests/riscof/zeronyte/env/link.ld rtl/DeepNyte/rv32i/src/test/resources/cumulative.S -o "$base.elf"
  timeout 90 spike --isa=rv32i_zmmul --log-commits "--log=$base.spike" \
    "+signature=$base.ref" +signature-granularity=4 "$base.elf"
  for cpu in "$@"; do
    sim="${LSU_BIN:-tests/sim/build}/${cpu}_sim"
    for wait in 0 6 19; do
      run="$base.$cpu.$wait"
      "$sim" --elf "$base.elf" --signature "$run.sig" --execution "$run.exec" \
        --wait-cycles "$wait" --trace "$run.trace" --log "$run.log"
      cmp "$base.ref" "$run.sig"
      python3 tests/riscof/issue_trace.py "$run.trace" "$base.spike" "$base.elf"
    done
  done
  local packed=() legacy=()
  for cpu in "$@"; do
    case "$cpu" in
      step64|pool64|line64|pool128|silk64|flight64|harp64|turn64|arc64|bay64|cove64|quay64|braid64|knot64|span64|ribbon64|weft64|dash64) packed+=("$cpu");;
      *) legacy+=("$cpu");;
    esac
  done
  if ((${#packed[@]})); then
    python3 tests/sim/issue_study/lsu/packed_probe.py "$base" "${packed[@]}"
    if ((${#legacy[@]})); then mv "$base.csv" "$base.packed.csv"; fi
  fi
  if ((${#legacy[@]})); then python3 tests/sim/issue_study/lsu/cumulative.py "$base" "${legacy[@]}"; fi
}

exercise "$out/cumulative" "$@"
wide=()
for cpu in "$@"; do
  case "$cpu" in step64|pool64|line64|pool128|silk64|flight64|harp64|turn64|arc64|bay64|cove64|quay64|braid64|knot64|span64|ribbon64|weft64|dash64|carry64|launch64|pulse64|surge64|spark64|pivot64|shelter64|bridge64|reach64|chain64|weave64|splice64|rejoin64|crest64|glide64|trim64|sprint64|prism64|jet64|stride64) wide+=("$cpu");; esac
done
if ((${#wide[@]})); then exercise "$out/isolated" "${wide[@]}"; fi
