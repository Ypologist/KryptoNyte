#!/usr/bin/env bash
# Run the same verified image and reference through three builds.
set -euo pipefail
if [[ $# != 4 ]]; then
  echo "usage: bash measure.sh PREPARED REACH8 REACH10 BROOK10" >&2
  exit 2
fi
d=$(cd "$(dirname "$0")";pwd)
unset PYTHONOPTIMIZE TERRACE_GU TERRACE_PREFETCH SUMMIT_DIRECT SUMMIT_REREAD
export LC_ALL=C SUMMIT_GROVE=1 SUMMIT_FOLD=0 SUMMIT_RELAY=0 SUMMIT_WEAVE=0 SUMMIT_TIDE=0
sims=("$(realpath "$2")" "$(realpath "$3")" "$(realpath "$4")")
cd "$1"
sha256sum --quiet -c prepared.sha
python3 -B "$d/verify.py"
for sim in "${sims[@]}";do test -x "$sim";done
for key in reach8 reach10 plain stride indexed combined; do
  case "$key" in
    reach8)   exe=${sims[0]}; mask=0 ;;
    reach10)  exe=${sims[1]}; mask=0 ;;
    plain)    exe=${sims[2]}; mask=0 ;;
    stride)   exe=${sims[2]}; mask=1 ;;
    indexed)  exe=${sims[2]}; mask=2 ;;
    combined) exe=${sims[2]}; mask=3 ;;
  esac
  if [[ -f "$key.ok" ]];then
    sha256sum --quiet -c "$key.ok"
    echo "$(sha256sum "$exe" |cut -d' ' -f1)  $exe" |cmp - <(head -n1 "$key.ok")
    continue
  fi
  test ! -e "$key.log";test ! -e "$key.trace"
  sha256sum "$exe" kernel.elf reference >"$key.inputs"
  SUMMIT_BROOK="$mask" "$exe" --elf kernel.elf --wait 0 --cycles 8000000 \
    --trace "$key.trace" --spike reference >"$key.log" 2>&1
  grep '^matched=' "$key.log"
  sha256sum --quiet -c "$key.inputs"
  sha256sum "$exe" kernel.elf reference "$key.log" "$key.trace" >"$key.ok"
done
sha256sum --quiet -c prepared.sha
echo 0 >rtl.rc
python3 -B "$d/extract.py"
