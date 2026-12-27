#!/usr/bin/env bash
# Count adjacent dependent shift pairs, before applying hardware limits.
# Arguments are the GU100 image root and a new output directory.
set -euo pipefail
d=$(cd "$(dirname "$0")";pwd)
images=$1; out=$2
mkdir -p "$out"
c++ -Wall -Werror -O3 -std=c++17 "$d/bound.cpp" -o "$out/bound"
c++ -Wall -Werror -O3 -std=c++17 "$d/visits.cpp" -o "$out/visits"
run_case() {
    local elf="$images/$1/code.elf"
    echo "$5  $elf" | sha256sum -c - >&2
    spike -m256 --isa=rv64gc --priv=msu --log-commits --log=/dev/stdout "$elf" |
        "$out/bound" "$2" 80000000 |
        "$out/visits" "$2" "$3" "$4" >"$out/$1.csv"
}
run_case gzu 34373579 11905 34371243 ab029e36e90c2812b3b1f469e66a67d22a56c276cd8944a1334987a0c8fdbdce
run_case gzu-validation 34367274 11978 34364941 930d912f9202715efd2cbd2ffcef7ec8f6b22c9006d4b13972b95f83b8e3eef9
python3 -B "$d/fields.py" "$out"
