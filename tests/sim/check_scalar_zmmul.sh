#!/usr/bin/env bash
# Compare one or more opt-in scalar implementations with the same fresh Spike records.
set -euo pipefail
cd "$(dirname "$0")/../.."
sim=tests/sim
suite=tests/output/conformance/mulflow
if [[ ${1:-} == --reuse ]]; then
  shift
else
  bash "$sim/check_window.sh" mulflow
fi
mapfile -t cases < <(find "$suite" -path '*/dut/test.elf' | sort)
[[ ${#cases[@]} == 44 && $(find "$suite/I" "$suite/hints" "$suite/privilege" -path '*/dut/test.elf' | wc -l) == 40 ]]
for op in mul mulh mulhu mulhsu; do test -s "$suite/M/src/$op-01.S/dut/test.elf"; done

: "${1:?select 1/2/3/4, staged, cycle, ooo, specu, quad32, tag, simul2, ...}"
export ZMMUL=1
for name in "$@"; do
  case "$name" in
    ''|*[!a-z0-9]*|d7mul|mul4|mulflow|muladd|flow64|pair64|surge64|spark64|ribbon64|weft64|dash64|step64|pool64|line64|pool128|silk64|flight64|harp64|turn64|arc64|bay64|cove64|quay64|braid64|knot64|span64|pivot64|shelter64|bridge64|reach64|chain64|weave64|splice64|rejoin64|crest64|glide64|trim64|sprint64|prism64|jet64|stride64|pulse64|launch64|carry64)
      echo "Unsupported or already has products: $name" >&2; exit 2;;
  esac
  out="tests/output/scalar-zmmul/$name"
  mkdir -p "$out"
  out=$(mktemp -d "$out/run.XXXXXXXX")
  fixture="$out/mul_hazards"
  "${RISCV_TOOLCHAIN_PREFIX:-riscv64-unknown-elf-}gcc" -nostdlib -march=rv32i_zmmul -mabi=ilp32 -mno-relax \
    -T tests/riscof/zeronyte/env/link.ld rtl/DuoIssueNyte/rv32i/src/test/resources/mul_hazards.S -o "$fixture.elf"
  timeout 30 spike --isa=rv32i_zmmul --log-commits "--log=$fixture.spike" \
    "+signature=$fixture.ref" +signature-granularity=4 "$fixture.elf"
  python3 - "$fixture.ref" <<'PYTHON'
from pathlib import Path
import sys
expected = [0, -1, -1, 1, 1, 0, -1, -2, 0, 0, 9, 81, 729, 39, 0, 216, 90]
if [int(w, 16) for w in Path(sys.argv[1]).read_text().split()] != [v & 0xffffffff for v in expected]:
    raise ValueError("unexpected directed Spike signature")
PYTHON
  case "$name" in
    simul[124]|solo[124])
      mode=${name%?}
      n=${name: -1}
      opts=()
      if [[ $mode == solo ]]; then opts=(--solo-mode); fi
      bash "$sim/build_simul.sh" "$n" "$mode"
      python3 "$sim/smt_reference.py" "$suite" "$sim/build" "$out/parallel" "$n" "${opts[@]}" --zmmul
      harts=()
      for ((i=0; i<n; i++)); do harts+=(--elf "$fixture.elf"); done
      for wait in 0 6; do
        dest="$out/wait$wait"
        mkdir "$dest"
        "$sim/build/${mode}z${n}_sim" --out "$dest" --wait-cycles "$wait" "${harts[@]}"
        for ((i=0; i<n; i++)); do
          cmp "$fixture.ref" "$dest/h$i.sig"
          python3 tests/riscof/issue_trace.py "$dest/h$i.trace" "$fixture.spike" "$fixture.elf"
        done
      done
      echo "PASS $name $out"
      continue
      ;;
    [1234]) project=DuoIssueNyte; task="Issue $name"; base="issue$name";;
    staged|cycle) project=DuoIssueNyte; task="${name^}"; base="issue$name";;
    ooo) project=ReorderNyte; task=Reorder; base=reorder;;
    specu) project=SpecuNyte; task=Specu; base=specu;;
    unified|early|combined|balanced) project=SpecuNyte; task="Control $name"; base=$name;;
    pair32|quad32|quad64) project=QuadReorderNyte; task="Quad $name"; base=$name;;
    deep) project=DeepNyte; task=Deep; base=deep;;
    *) project=DeepNyte; task="Deep $name"; base=$name;;
  esac
  (cd "rtl/$project/rv32i" && sbt "runMain scabook.riscv.Generate$task zmmul")
  ISSUE_WIDTH=$name bash "$sim/build_issue_sim.sh"
  for elf in "${cases[@]}" "$fixture.elf"; do
    ref=$(dirname "$elf")/../ref
    log="$ref/spike.log"
    sig="$ref/Reference-Spike.signature"
    if [[ $elf == "$fixture.elf" ]]; then log="$fixture.spike"; sig="$fixture.ref"; fi
    for wait in 0 6; do
      run="$out/$(basename "$(dirname "$(dirname "$elf")")").$wait"
      if [[ $elf == "$fixture.elf" ]]; then run="$fixture.$wait"; fi
      "$sim/build/${base}z_sim" --elf "$elf" --trace "$run.trace" --signature "$run.sig" \
        --log "$run.log" --wait-cycles "$wait"
      cmp "$sig" "$run.sig"
      python3 tests/riscof/issue_trace.py "$run.trace" "$log" "$elf"
    done
  done
  echo "PASS $name 44 architectural ELFs plus dependencies at waits 0/6 $out"
done
