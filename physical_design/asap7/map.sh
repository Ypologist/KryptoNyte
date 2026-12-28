#!/usr/bin/env bash
# Usage: map.sh name TOP generated-directory
set -euo pipefail
: "${ASAP7_LIB:?absolute path to the prepared TT Liberty}"
: "${ASAP7_OUT:?absolute path to a scratch directory}"
[[ $# == 3 && $1 =~ ^[a-z0-9]+$ && $2 =~ ^[a-zA-Z0-9_]+$ ]]
here=$(cd "$(dirname "$0")" && pwd)
out=$ASAP7_OUT/$1
# Yosys tee needs a single filename token. Use a symlink for mount names with spaces.
[[ $out =~ ^/[a-zA-Z0-9_./+-]+$ && $ASAP7_LIB == /* ]] || {
  echo "Use an absolute path without spaces or special characters for ASAP7_OUT" >&2
  exit 2
}
mkdir -p "$out"
if [[ -e "$out/abc.sha256" || -e "$out/rtl.sha256" ]]; then
  echo "Use a fresh output directory for each mapped design" >&2
  exit 2
fi
# Optional crossed experiment. Keep the ABC program constant as Yosys
# changes. With no override, retain the original bundled-ABC command.
abc_args=""
if [[ -n ${ASAP7_ABC:-} ]]; then
  [[ $ASAP7_ABC =~ ^/[a-zA-Z0-9_./+-]+$ && -f $ASAP7_ABC && -x $ASAP7_ABC ]] || {
    echo "Use an absolute executable path without spaces for ASAP7_ABC" >&2
    exit 2
  }
  abc_args=" -exe $ASAP7_ABC"
  sha256sum "$ASAP7_ABC" > "$out/abc.sha256"
fi
# New dump formats use internal handles. Only the diagnostic tap needs
# names matching write_verilog -norename. The design and passes are unchanged.
dump_args=""
if yosys -Q -T -p 'help dump' | grep -E '^[[:space:]]+-readable([[:space:]]|$)' >/dev/null; then
  dump_args=" -readable"
fi
cd "$3"
sha256sum *.sv > "$out/rtl.sha256"
printf '%s\n' "$2" > "$out/top"
yosys -p "
  read_verilog -sv *.sv
  hierarchy -check -top $2
  synth -top $2 -flatten -noabc
  dfflibmap -liberty \"$ASAP7_LIB\"
  tee -q -o $out/dff.il dump$dump_args t:DFF* t:\$_NOT_
  abc$abc_args -script \"$here/core.abc\" -liberty \"$ASAP7_LIB\" -constr \"$here/load.constr\" -D 1000
  clean
  stat -liberty \"$ASAP7_LIB\"
  write_verilog -simple-lhs -noattr -noexpr -nodec \"$out/netlist.v\"
  write_verilog -norename -noattr -noexpr -simple-lhs -nodec \"$out/names.v\"
" > "$out/map.log" 2>&1
grep -E 'Chip area|ABC: .*Delay =|Number of cells:' "$out/map.log" |tail -3
(cd "$out" && sha256sum netlist.v > netlist.sha256)
