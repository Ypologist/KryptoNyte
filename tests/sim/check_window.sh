#!/usr/bin/env bash
# Full strict-RV32I gate, followed by variable-latency execution tests.
set -euo pipefail
cd "$(dirname "$0")/../.."
name=${1:-specu}
testTask=test
subdir=
case "$name" in
  retimed|credit|names72|names76|drain|stream|sustained|btb|btbif|ras|stack|ahead|relay|tag|fusion|fusion2|indexed|coupled|scout|tagwatch|tandem|checkpoint|prefix|d7mul|mul4|mulflow|rapid|swift|pstack|pahead|ptag|plink|pqueue|ptwin|pslice|pburst|pfinish|carry64|launch64|pulse64|surge64|spark64|step64|pool64|line64|pool128|silk64|flight64|harp64|turn64|arc64|bay64|cove64|quay64|braid64|knot64|span64|ribbon64|weft64|dash64|pivot64|shelter64|bridge64|reach64|chain64|weave64|splice64|rejoin64|crest64|glide64|trim64|sprint64|prism64|jet64|stride64|paced|muladd|flow64|pair64)
    model=DeepNyte
    processor=$name
    width=4
    subdir="/$name"
    testTask="testOnly *${name^}*Spec"
    ;;
  deep) model=DeepNyte; processor=deepnyte; width=4 ;;
  specu) model=SpecuNyte; processor=specunyte; width=2 ;;
  unified|early|combined|balanced)
    model=SpecuNyte
    processor=$name
    width=2
    subdir="/$name"
    testTask="testOnly *${name^}Spec"
    ;;
  pair32|quad32|quad64)
    model=QuadReorderNyte
    processor=$name
    width=4
    if [[ $name == pair32 ]]; then width=2; fi
    subdir="/$name"
    testTask="testOnly *${name^}Spec"
    ;;
  *) echo "Unknown speculative configuration" >&2; exit 1 ;;
esac
case "$name" in
  pqueue|ptwin|pslice|pburst|pfinish|carry64|launch64|pulse64|surge64|spark64|step64|pool64|line64|pool128|silk64|flight64|harp64|turn64|arc64|bay64|cove64|quay64|braid64|knot64|span64|ribbon64|weft64|dash64|pivot64|shelter64|bridge64|reach64|chain64|weave64|splice64|rejoin64|crest64|glide64|trim64|sprint64|prism64|jet64|stride64) testTask+=" *PendingStoresSpec" ;;
esac
core="rtl/$model/rv32i"
sim="tests/sim/build/${name}_sim"
out="$core/target$subdir"
rtl="$core/generated$subdir"
export PATH="${RISCV_TOOLCHAIN_ROOT:-$PWD/.venv/tools/riscv}/bin:$PATH"
(cd "$core" && sbt "$testTask")
mkdir -p "$out"
tests/run_riscv_conformance_tests.sh --processor "$processor"
verilator --lint-only -I"$rtl" --top-module RiscvSpeculative "$rtl/RiscvSpeculative.sv"
# Replay every architectural ELF with variable response latency as well.
suite=tests/output/conformance/"$processor"
count=0
while IFS= read -r elf; do
  dut=$(dirname "$elf")
  count=$((count + 1))
  "$sim" --elf "$dut/test.elf" --signature "$dut/wait.sig" \
    --trace "$dut/wait.trace" --wait-cycles 6 --log "$dut/wait.log"
  cmp "$dut/../ref/Reference-Spike.signature" "$dut/wait.sig"
  python3 tests/riscof/issue_trace.py "$dut/wait.trace" "$dut/../ref/spike.log" "$dut/test.elf"
done < <(find "$suite" -path '*/dut/test.elf' | sort)
expected=40
if [[ $name == d7mul || $name == mul4 || $name == mulflow || $name == rapid || $name == swift || $name == pstack || $name == pahead || $name == ptag || $name == plink || $name == pqueue || $name == ptwin || $name == pslice || $name == pburst || $name == pfinish || $name == carry64 || $name == launch64 || $name == pulse64 || $name == surge64 || $name == spark64 || $name == ribbon64 || $name == weft64 || $name == dash64 || $name == step64 || $name == pool64 || $name == line64 || $name == pool128 || $name == silk64 || $name == flight64 || $name == harp64 || $name == turn64 || $name == arc64 || $name == bay64 || $name == cove64 || $name == quay64 || $name == braid64 || $name == knot64 || $name == span64 || $name == pivot64 || $name == shelter64 || $name == bridge64 || $name == reach64 || $name == chain64 || $name == weave64 || $name == splice64 || $name == rejoin64 || $name == crest64 || $name == glide64 || $name == trim64 || $name == sprint64 || $name == prism64 || $name == jet64 || $name == stride64 || $name == paced || $name == flow64 || $name == pair64 || $name == muladd ]]; then
  expected=44
  for op in mul mulh mulhsu mulhu; do
    [[ $(find "$suite" -iname "*$op-*.S" -type d | wc -l) == 1 ]]
  done
fi
[[ $count == "$expected" && $count == "$(find "$suite" -name "DUT-$model.signature" | wc -l)" ]]
echo "Verified $count architectural programs with memory waits"
fixtures=(pairs width_stress rob_wrap speculation)
if [[ $model == SpecuNyte && -n $subdir ]]; then fixtures+=(control); fi
for fixture in "${fixtures[@]}"; do
  src=rtl/DuoIssueNyte/rv32i/src/test/resources
  if [[ $fixture == rob_wrap ]]; then src=rtl/ReorderNyte/rv32i/src/test/resources; fi
  if [[ $fixture == speculation || $fixture == control ]]; then src=rtl/SpecuNyte/rv32i/src/test/resources; fi
  "${RISCV_TOOLCHAIN_PREFIX:-riscv64-unknown-elf-}gcc" -nostdlib -march=rv32i -mabi=ilp32 -mno-relax \
    -T tests/riscof/zeronyte/env/link.ld "$src/$fixture.S" -o "$out/$fixture.elf"
  timeout 30 spike --isa=rv32i --log-commits "--log=$out/$fixture.spike" \
    "+signature=$out/$fixture.ref" +signature-granularity=4 "$out/$fixture.elf"
  for delay in 0 6; do
    run="$out/$fixture.$delay"
    "$sim" --elf "$out/$fixture.elf" --signature "$run.sig" \
      --trace "$run.trace" --execution "$run.exec" --wait-cycles "$delay"
    cmp "$out/$fixture.ref" "$run.sig"
    python3 tests/riscof/issue_trace.py "$run.trace" "$out/$fixture.spike" "$out/$fixture.elf"
  done
done
# Require real OoO grants, retirement-width saturation, rename reuse and
# recovery. In the first delayed alias pair the older store holds the
# port. The private-load variants must retry the load in order instead
# of relying on the legacy unqualified, same-row store bypass.
private=0
case "$name" in rapid|swift|pstack|pahead|ptag|plink|pqueue|ptwin|pslice|pburst|pfinish|carry64|launch64|pulse64|surge64|spark64|step64|pool64|line64|pool128|silk64|flight64|harp64|turn64|arc64|bay64|cove64|quay64|braid64|knot64|span64|ribbon64|weft64|dash64|pivot64|shelter64|bridge64|reach64|chain64|weave64|splice64|rejoin64|crest64|glide64|trim64|sprint64|prism64|jet64|stride64|paced) private=1;; esac
awk -v width="$width" -v private="$private" 'NR>1 {
  if ($4 == 2^width - 1) full++
  if ($2 && $8) bypass++
  if ($10) hits++
  if ($9 == "ack" && $12 ~ /80000014,/) ordered++
  alloc += $6
  if ($11) redirects++
  if (split($12,pcs,",") == width+1) wide++
} END {exit !(alloc > 128 && full && wide && bypass && redirects &&
              (private ? (!hits && ordered == 1) : hits))}' "$out/speculation.6.exec"
if [[ $model == SpecuNyte && -n $subdir ]]; then
  # The second delayed pair comes from the same original bank. A ready
  # unblocked first branch resolves in EX two cycles before retirement.
  awk -v mode="$name" '
    $5 == "80000020,80000028" { together++ }
    $11 == 1 && !first { first = $1 }
    $12 ~ /80000058,/ { commit = $1 }
    END { exit !(first && commit && together+0 == (mode != "early") &&
                 commit-first == (mode == "unified" ? 0 : 2)) }
  ' "$out/control.6.exec"
fi
case "$name" in
  jet64|sprint64|trim64|spark64|pivot64|shelter64|bridge64|reach64|chain64|weave64|splice64|rejoin64|crest64|glide64) bash tests/sim/issue_study/lsu/retry.sh "$name" ;;
esac
echo "$name passed RTL, lint, RISCOF, ELF and speculative execution checks"
