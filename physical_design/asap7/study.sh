#!/usr/bin/env bash
# Paths refer to the generated directories at the revisions in README.md.
set -euo pipefail
: "${BOOK_SYNTH:?}" "${DUO56:?}" "${ROB57:?}" "${SPEC58:?}" "${QUAD59:?}"
: "${DEEP60:?}" "${CTRL61:?}" "${ASAP7_LIB:?}" "${ASAP7_OUT:?}"
here=$(cd "$(dirname "$0")" && pwd)
case ${1:-run} in
  run|check) mode=${1:-run} ;;
  *) echo "Usage: study.sh [run|check]" >&2; exit 2 ;;
esac

run() {
  local name=$1 target=$ASAP7_OUT/$1 digest
  if [[ $mode == run ]]; then
    [[ ! -e $target ]] || { echo "Use fresh scratch for $name" >&2; exit 1; }
    "$here/map.sh" "$@"
    "$here/sta.sh" "$target"
  fi
  [[ $(cat "$target/top") == "$2" ]]
  (cd "$target" && sha256sum -c netlist.sha256)
  (cd "$3" && sha256sum -c "$target/rtl.sha256" --quiet)
  digest=$(cd "$3" && sha256sum *.sv | LC_ALL=C sort -k2 | sha256sum | cut -d' ' -f1)
  grep -qx "$digest  $name" "$here/inputs.sha256" || {
    echo "Generated input set differs for $name" >&2; exit 1
  }
  echo "Verified $name"
}

run fe RiscvFetchExecute "$BOOK_SYNTH/rv32i_unpipelined"
run nofwd RiscvPipelined "$BOOK_SYNTH/rv32i_pipelined_nofwd"
run pipe RiscvPipelined "$BOOK_SYNTH/rv32i_pipelined"
run btfn RiscvPipelined "$BOOK_SYNTH/rv32i_pipelined_btfn"
run gshare RiscvPipelined "$BOOK_SYNTH/rv32i_pipelined_gshare"
run issue1 RiscvSingleIssue "$DUO56/1"
for i in 2 3 4; do
  run "issue$i" "RiscvSuperscalar${i}Way" "$DUO56/$i"
done
run reorder RiscvOutOfOrder "$ROB57"
run specu RiscvSpeculative "$SPEC58"
for n in pair32 quad32 quad64; do run "$n" RiscvSpeculative "$QUAD59/$n"; done
run deep RiscvSpeculative "$DEEP60"
for n in unified early combined; do run "$n" RiscvSpeculative "$CTRL61/$n"; done
if [[ -n ${BALANCED:-} ]]; then
  run balanced RiscvSpeculative "$BALANCED"
fi
if [[ -n ${RETIMED:-} ]]; then
  run retimed RiscvSpeculative "$RETIMED"
fi
if [[ -n ${STAGED:-} ]]; then
  run staged RiscvStagedIssue "$STAGED"
fi
if [[ -n ${CYCLE:-} ]]; then
  run cycle RiscvCycle "$CYCLE"
fi
if [[ -n ${DRAIN:-} ]]; then
  run drain RiscvSpeculative "$DRAIN"
fi
if [[ -n ${TRIALS:-} ]]; then
  for n in cycle1 cycle2; do run "$n" RiscvCycle "$TRIALS/$n"; done
  for n in drain1 drain2 drain3 drain4 drain5 drain6; do
    run "$n" RiscvSpeculative "$TRIALS/$n"
  done
fi
