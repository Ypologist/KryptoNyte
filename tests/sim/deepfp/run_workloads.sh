#!/usr/bin/env bash
# Same benchmark timer and verification boundary as Flow32.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
chapter=$(realpath "${1:?path to the textbook Latex/chapter19/ilp directory}")
out=$(realpath -m "${2:?scratch directory for images and retirement records}")
python3 "$here/workloads.py" "$chapter" "$out"
for dir in "$out"/o[13]/*/fd; do
  "$here/../build/deepfp_sim" --bin "$dir/code.bin" --tohost 0x80040000 \
    --log "$dir/rtl.log" --max-cycles 160000000 > "$dir/rtl.raw"
  python3 "$here/check_trace.py" "$dir"
done
