#!/usr/bin/env bash
set -euo pipefail
sim=$(cd "$(dirname "$0")" && pwd)
width=${ISSUE_WIDTH:-2}
name="issue${width}"
rtl="$sim/../../rtl/DuoIssueNyte/rv32i/generated/$width"
flags="-DISSUE_WIDTH=$width"
opt=()
case "$width" in
  weft64|dash64|step64|pool64|line64|pool128|silk64|flight64|harp64|turn64|arc64|bay64|cove64|quay64|braid64|knot64|span64|ribbon64)
    opt=(-MAKEFLAGS "OPT_FAST=-O3")
    top=RiscvSpeculative
    name=$width
    flags="-DISSUE_WIDTH=4 -DSPECULATIVE -DD7_PACKED -DD7_LSU -DD7_TWO_LOADS"
    case "$name" in braid64|knot64) flags+=" -DD7_SCOUT_FETCH";; esac
    case "$name" in flight64|harp64|turn64|arc64|bay64|cove64|quay64|braid64|knot64|span64) flags+=" -DD7_LOAD_RETRY";; esac
    rtl="$sim/../../rtl/DeepNyte/rv32i/generated/$name"
    ;;
  pair32|quad32|quad64)
    opt=(-MAKEFLAGS "OPT_FAST=-O3")
    top=RiscvSpeculative
    name=$width
    lanes=4
    if [[ $name == pair32 ]]; then lanes=2; fi
    flags="-DISSUE_WIDTH=$lanes -DSPECULATIVE"
    rtl="$sim/../../rtl/QuadReorderNyte/rv32i/generated/$name"
    ;;
  deep|retimed|credit|names72|names76|drain|stream|sustained|btb|btbif|ras|stack|ahead|relay|tag|fusion|fusion2|indexed|coupled|scout|tagwatch|tandem|checkpoint|prefix|d7mul|mul4|mulflow|rapid|swift|pstack|pahead|ptag|plink|pqueue|ptwin|pslice|pburst|pfinish|carry64|launch64|pulse64|surge64|spark64|pivot64|shelter64|bridge64|reach64|chain64|weave64|splice64|rejoin64|crest64|glide64|trim64|sprint64|prism64|jet64|stride64|paced|muladd|flow64|pair64)
    opt=(-MAKEFLAGS "OPT_FAST=-O3")
    top=RiscvSpeculative
    name=$width
    flags="-DISSUE_WIDTH=4 -DSPECULATIVE"
    rtl="$sim/../../rtl/DeepNyte/rv32i/generated"
    if [[ $name == pair64 || $name == muladd ]]; then flags+=" -DPRODUCT_PAIR"; fi
    if [[ $name != deep ]]; then rtl+="/$name"; fi
    if [[ $name == checkpoint || $name == prefix || $name == drain || $name == d7mul || $name == mul4 || $name == mulflow || $name == rapid || $name == swift || $name == pstack || $name == pahead || $name == ptag || $name == plink || $name == pqueue || $name == ptwin || $name == pslice || $name == pburst || $name == pfinish || $name == carry64 || $name == launch64 || $name == pulse64 || $name == surge64 || $name == spark64 || $name == pivot64 || $name == shelter64 || $name == bridge64 || $name == reach64 || $name == chain64 || $name == weave64 || $name == splice64 || $name == rejoin64 || $name == crest64 || $name == glide64 || $name == trim64 || $name == sprint64 || $name == prism64 || $name == jet64 || $name == stride64 || $name == paced || $name == flow64 || $name == pair64 || $name == muladd || $name == stream || $name == sustained || $name == btb || $name == btbif || $name == ras || $name == stack || $name == ahead || $name == relay || $name == tandem || $name == tagwatch || $name == scout || $name == coupled || $name == tag || $name == indexed || $name == fusion || $name == fusion2 ]]; then flags+=" -DREGISTERED_RECOVERY"; fi
    if [[ $name == pfinish || $name == carry64 || $name == launch64 || $name == pulse64 || $name == surge64 || $name == spark64 || $name == pivot64 || $name == shelter64 || $name == bridge64 || $name == reach64 || $name == chain64 || $name == weave64 || $name == splice64 || $name == rejoin64 || $name == crest64 || $name == glide64 || $name == trim64 || $name == sprint64 || $name == prism64 || $name == jet64 || $name == stride64 || $name == pburst || $name == pslice || $name == ptwin || $name == pqueue || $name == plink || $name == ptag || $name == pahead || $name == ahead || $name == relay || $name == tandem || $name == tagwatch || $name == scout || $name == coupled || $name == tag ]]; then flags+=" -DD7_BTB -DD7_RAS -DD7_STACK_ONLY -DD7_AHEAD"; fi
    if [[ $name == rejoin64 ]]; then flags+=" -DD7_CHECKPOINT"; fi
    if [[ $name == weave64 ]]; then flags+=" -DD7_CHECKPOINT"; fi
    if [[ $name == chain64 ]]; then flags+=" -DD7_CHECKPOINT"; fi
    if [[ $name == reach64 ]]; then flags+=" -DD7_CHECKPOINT"; fi
    if [[ $name == bridge64 ]]; then flags+=" -DD7_CHECKPOINT"; fi
    if [[ $name == shelter64 ]]; then flags+=" -DD7_CHECKPOINT -DD7_SPARE_READ"; fi
    if [[ $name == pivot64 ]]; then flags+=" -DD7_CHECKPOINT -DD7_SPARE_READ"; fi
    if [[ $name == checkpoint || $name == prefix ]]; then flags+=" -DD7_CHECKPOINT -DD7_BTB -DD7_RAS -DD7_STACK_ONLY -DD7_AHEAD"; fi
    if [[ $name == pstack || $name == stack ]]; then flags+=" -DD7_BTB -DD7_RAS -DD7_STACK_ONLY"; fi
    if [[ $name == ras ]]; then flags+=" -DD7_BTB -DD7_RAS"; fi
    if [[ $name == btb || $name == btbif ]]; then flags+=" -DD7_BTB"; fi
    if [[ $name == fusion || $name == fusion2 ]]; then flags+=" -DD7_FUSION"; fi
    ;;
  specu|unified|early|combined|balanced)
    opt=(-MAKEFLAGS "OPT_FAST=-O3")
    top=RiscvSpeculative
    name=$width
    flags="-DISSUE_WIDTH=2 -DSPECULATIVE"
    rtl="$sim/../../rtl/SpecuNyte/rv32i/generated"
    if [[ $name != specu ]]; then
      flags+=" -DCONTROL"
      if [[ $name != early ]]; then flags+=" -DUNIFIED"; fi
      rtl+="/$name"
    fi
    ;;
  ooo)
    top=RiscvOutOfOrder
    name=reorder
    flags="-DISSUE_WIDTH=1 -DREORDER"
    rtl="$sim/../../rtl/ReorderNyte/rv32i/generated"
    ;;
  cycle) top=RiscvCycle; flags="-DISSUE_WIDTH=1" ;;
  staged) top=RiscvStagedIssue; flags="-DISSUE_WIDTH=1" ;;
  1) top=RiscvSingleIssue ;;
  2|3|4) top=RiscvSuperscalar${width}Way ;;
  *) echo "Invalid ISSUE_WIDTH" >&2; exit 1 ;;
esac
suffix=
if [[ ${ZMMUL:-0} == 1 ]]; then
  suffix=z
  rtl="${rtl%%/generated*}/generated/zmmul/$name"
  verilator --lint-only --top-module "$top" -I"$rtl" "$rtl/$top.sv"
fi
obj="$sim/build/$name${suffix}_obj"
mkdir -p "$obj"
if [[ $flags == *-DD7_PACKED* ]]; then
  printf '%s\n' '`verilator_config' 'public_flat -module "RiscvSpeculative" -var "*watchRam*"' > "$obj/ram.vlt"
  if [[ $flags == *-DD7_LOAD_RETRY* ]]; then
    # Keep the actual validation veto observable even when the predictor
    # changes which internal nets Verilator would normally inline.
    printf '%s\n' 'public_flat -module "RiscvSpeculative" -var "retry"' \
      'public_flat -module "RiscvSpeculative" -var "exValid_*"' >> "$obj/ram.vlt"
  fi
  opt+=("$obj/ram.vlt")
fi
if [[ $name == tandem || $name == tagwatch || $name == scout || $name == coupled ]]; then
  taps=(watchFront watchPush watchWrite watchPop watchReady)
  if [[ $name == scout || $name == coupled ]]; then
    taps+=(loadNames_watchLoad)
    flags+=" -DD7_PROBE"
  fi
  {
    echo '`verilator_config'
    for tap in "${taps[@]}"; do
      printf 'public_flat -module "RiscvSpeculative" -var "%s"\n' "$tap"
    done
  } > "$obj/block.vlt"
  opt+=("$obj/block.vlt")
  flags+=" -DD7_BLOCKS"
fi
if [[ $name == rapid || $name == swift || $name == pstack || $name == pahead || $name == ptag || $name == plink || $name == pqueue || $name == ptwin || $name == pslice || $name == pburst || $name == pfinish || $name == carry64 || $name == launch64 || $name == pulse64 || $name == surge64 || $name == spark64 || $name == pivot64 || $name == shelter64 || $name == bridge64 || $name == reach64 || $name == chain64 || $name == weave64 || $name == splice64 || $name == rejoin64 || $name == crest64 || $name == glide64 || $name == trim64 || $name == sprint64 || $name == prism64 || $name == jet64 || $name == stride64 || $name == paced ]]; then
  printf '%s\n' '`verilator_config' 'public_flat -module "RiscvSpeculative" -var "*watchRam*"' > "$obj/ram.vlt"
  opt+=("$obj/ram.vlt")
  flags+=" -DD7_LSU"
fi
if [[ $name == pfinish || $name == carry64 || $name == launch64 || $name == pulse64 || $name == surge64 || $name == spark64 || $name == pivot64 || $name == shelter64 || $name == bridge64 || $name == reach64 || $name == chain64 || $name == weave64 || $name == splice64 || $name == rejoin64 || $name == crest64 || $name == glide64 || $name == trim64 || $name == sprint64 || $name == prism64 || $name == jet64 || $name == stride64 || $name == pburst || $name == pslice || $name == ptwin ]]; then
  printf '%s\n' 'public_flat -module "RiscvSpeculative" -var "read*fragment"' >> "$obj/ram.vlt"
  flags+=" -DD7_TWO_LOADS"
fi
case "$name" in
  jet64|sprint64|spark64|pivot64|shelter64|bridge64|reach64|chain64|weave64|splice64|rejoin64|crest64|glide64|trim64)
    flags+=" -DD7_LOAD_RETRY"
    # Preserve the pre-arbitration bank masks for the PC observer.
    printf '%s\n' 'public_flat -module "RiscvSpeculative" -var "ready_*_layerCapture"' >> "$obj/ram.vlt"
    ;;
esac
if [[ $name == indexed ]]; then
  # A single internal observation, with no changes to the mapped port list.
  printf '%s\n' '`verilator_config' 'public_flat -module "RiscvSpeculative" -var "indexedRetired"' > "$obj/indexed.vlt"
  opt+=("$obj/indexed.vlt")
  flags+=" -DD7_INDEXED"
fi
verilator --cc --build -j 4 "${opt[@]}" --top-module "$top" --prefix VScalar -I"$rtl" \
  --Mdir "$obj" "$rtl/$top.sv" -CFLAGS "-std=c++17 $flags" \
  --exe "$sim/issue_sim.cpp" "$sim/elf_loader.cpp" "$sim/memory.cpp"
name+="$suffix"
cp "$obj/VScalar" "$obj/${name}_sim"
mv "$obj/${name}_sim" "$sim/build/"
