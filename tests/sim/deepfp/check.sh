#!/usr/bin/env bash
# A fresh output tree keeps the ACT header overlay separate from the suite.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
root=$(cd "$here/../../.." && pwd)
out=$(realpath -m "${1:?supply an unused scratch directory}")
mkdir -p "$out"
[[ ! -e "$out/ref" ]] || { echo "Choose a fresh ACT output directory" >&2; exit 2; }
cd "$root"
: "${RISCV_ARCH_TEST_ROOT:?set to the ACT3 checkout used by RISCOF}"
bash tests/sim/check_window.sh mulflow
"$here/generate.sh"
"$here/build.sh"
python3 "$here/directed.py" "$out/directed"
python3 "$here/replay.py" tests/output/conformance/mulflow "$out/base"
python3 "$here/references.py" "$out/ref"
python3 "$here/replay.py" "$out/ref/manifest.jsonl" "$out/fp"
