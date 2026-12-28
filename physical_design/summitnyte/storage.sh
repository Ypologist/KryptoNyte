#!/usr/bin/env bash
# Preserve the module hierarchy and report inferred storage before flattening.
set -euo pipefail
if [[ $# != 2 || ! -f $1/Confluence.sv ]]; then
  echo "Usage: storage.sh directory-of-generated-RTL new-output-directory" >&2
  exit 2
fi
here=$(cd "$(dirname "$0")" && pwd)
rtl=$(cd "$1" && pwd)
mkdir "$2"
out=$(cd "$2" && pwd)
cd "$out"
yosys -V | tee version
grep -q '^Yosys 0\.52 ' version || { echo "Use Yosys 0.52 for comparison" >&2; exit 2; }
# Run with a relative path to the generated directory. Each source is a
# separate file, including each emitted memory wrapper. Keep filenames in
# the manifest relative to that directory.
(cd "$rtl" && sha256sum *.sv) > generated.sha256
ln -s "$rtl" source
yosys -p '
  read_verilog -sv -defer source/*.sv
  hierarchy -check -top Confluence
  proc
  opt_clean
  check -assert
  tee -q -o design.json stat -json
  dump -m -o connections.il t:*_*x*
' > inventory.log 2>&1
(cd "$rtl" && sha256sum --quiet -c "$out/generated.sha256")
python3 -B "$here/storage.py" "$out"
