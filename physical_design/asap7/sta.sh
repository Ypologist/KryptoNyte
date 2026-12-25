#!/usr/bin/env bash
set -euo pipefail
: "${ASAP7_LIB:?set the TT Liberty path}"
here=$(cd "$(dirname "$0")" && pwd)
cd "$1"
sha256sum -c netlist.sha256
python3 "$here/registers.py" "$PWD"
sta -threads 2 -no_init -exit "$here/mapped.tcl" > sta.log 2>&1
grep -q '^Analysis complete$' sta.log
grep -q ' time 1ps' sta.log
grep -q ' capacitance 1fF' sta.log
if grep '^Error' sta.log; then exit 1; fi
grep -E '^Inventory|^worst slack' sta.log
