#!/usr/bin/env bash
# PD is the matching public ASAP7 directory. Map generated Chisel output only.
set -euo pipefail
: "$PD" "$ASAP7_LIB" "$ASAP7_OUT"
[[ $# == 2 ]]
here=$(cd "$(dirname "$0")" && pwd)
echo "86f53ce9a8ab73857f4020a5db7dd82694bef2162572c432ecda7c27e22ad0fa  $ASAP7_LIB" | sha256sum -c -
name=$1
case "$name" in
    small|wide|large|six|flight|paired|guarded|split) top=SummitSystem ;;
    hart|piped|protected) top=SummitHart ;;
    flight-hart) name=flightctl; top=SummitHart ;;
    div) top=QuotientLane ;;
    fpu) top=FloatingLane ;;
    mul) top=ProductLane ;;
    mmu) top=Sv39 ;;
    fma) top=FmaPipe ;;
    alu) top=IntegerLane ;;
    *) echo "Unknown or unbounded map preset $1" >&2; exit 2 ;;
esac
dir=$ASAP7_OUT/$name
if [[ $2 == --existing ]]; then
    test "$(cat "$dir/top")" = "$top"
else
    test ! -e "$dir/netlist.sha256" || { echo "Choose a new output directory or --existing" >&2; exit 2; }
    "$PD/map.sh" "$name" "$top" "$2"
fi
cd "$dir"
sha256sum -c netlist.sha256
if [[ $name == alu ]]; then
    sta -threads 2 -no_init -exit "$here/comb.tcl" > sta.log 2>&1
    grep 'Analysis complete' sta.log
    grep 'slack (' overall.rpt |head -1
else
    "$PD/sta.sh" "$dir"
fi
