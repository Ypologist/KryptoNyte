#!/usr/bin/env bash
# Compare the earlier and candidate interfaces with identical numerical cases.
set -euo pipefail
sim=$(cd "$(dirname "$0")" && pwd)
cd "$sim/../../../rtl/SummitNyte/rv64gc"
python3 prepare.py
if [[ ${ELABORATE:-1} != 0 ]];then
    sbt 'runMain scabook.riscv.GenerateSummit rapids-div' 'runMain scabook.riscv.GenerateSummit rapids-mul' \
        'runMain scabook.riscv.GenerateSummit div' 'runMain scabook.riscv.GenerateSummit mul'
fi
for trial in rapids-div rapids-mul div mul;do
    case $trial in
        rapids-div) top=RapidsDivide; style="-DTEST_DIV -DRAPIDS";;
        rapids-mul) top=RapidsProduct; style="-DRAPIDS";;
        div) top=QuotientLane; style="-DTEST_DIV";;
        mul) top=ProductLane; style="";;
    esac
    dir="$PWD/build/test-$trial"
    mkdir -p "$dir"
    (
        cd "generated/$trial"
        args=(--assert --top-module "$top" -I. -Iverification -Iverification/assert "$top.sv")
        layer=verification/assert/layers-"$top"-Verification-Assert.sv
        if [[ -f "$layer" ]];then args+=("$layer");fi
        verilator --lint-only "${args[@]}"
        verilator --cc --exe --build -O3 -j "${JOBS:-2}" --Mdir "$dir" \
          -CFLAGS "-std=c++17 $style" "${args[@]}" "$sim/rapids.cpp"
        "$dir/V$top"
    )
done
