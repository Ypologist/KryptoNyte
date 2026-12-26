#!/usr/bin/env bash
# Build one static RV64GC Linux ELF from the supplied pristine EEMBC tree.
set -euo pipefail
here=$(cd -- "$(dirname -- "$0")" && pwd)
source=${1:?usage: build-coremark.sh /path/to/pristine-coremark case out-dir}
case_name=${2:?case must be gzu or gzu-validation}
out=${3:?output directory required}
case "$case_name" in gzu|gzu-validation) ;; *) echo "unknown case: $case_name" >&2; exit 2;; esac
source=$(realpath "$source"); mkdir -p "$out"; out=$(realpath "$out")
rev=96a71e474305e2ba177bcc5427a46f5429582bc8
test "$(git -C "$source" rev-parse HEAD)" = "$rev" || { echo "expected EEMBC v1.02 $rev" >&2; exit 1; }
test -z "$(git -C "$source" status --porcelain)" || { echo "EEMBC source tree must be clean" >&2; exit 1; }
(cd "$source" && md5sum -c coremark.md5)
cc=${RISCV_CC:-riscv64-unknown-elf-gcc}
ld=${RISCV_LD:-ld.lld}
objdump=${RISCV_OBJDUMP:-riscv64-unknown-elf-objdump}
work="$out/.build-$case_name"; mkdir -p "$work"
validation=0; [[ $case_name == gzu-validation ]] && validation=1
flags=(-march=rv64gc -mabi=lp64d -mcmodel=medany -ffreestanding -fno-builtin -fno-stack-protector -nostdlib -DITERATIONS=100 -DTOTAL_DATA_SIZE=2000 -O3 -funroll-loops -DCOREMARK_VALIDATION=$validation)
units=(core_list_join core_main core_matrix core_state core_util)
objects=()
for unit in "${units[@]}"; do
  "$cc" "${flags[@]}" -I"$here" -I"$source" -c "$source/$unit.c" -o "$work/$unit.o"
  objects+=("$work/$unit.o")
done
"$cc" "${flags[@]}" -I"$here" -I"$source" -c "$here/linux_port.c" -o "$work/linux_port.o"
"$cc" "${flags[@]}" -c "$here/linux_start.S" -o "$work/linux_start.o"
"$ld" -m elf64lriscv -static -T "$here/linux.ld" -o "$out/coremark-$case_name" \
  "$work/linux_start.o" "${objects[@]}" "$work/linux_port.o"
chmod 755 "$out/coremark-$case_name"
"$objdump" -d --disassemble=main "$out/coremark-$case_name" > "$out/coremark-$case_name.main.disasm"
python3 - "$out/coremark-$case_name.main.disasm" "$out/coremark-$case_name.roi" <<'PYCODE'
from pathlib import Path
import re, sys
lines = Path(sys.argv[1]).read_text().splitlines()
insn = re.compile(r'^\s*([0-9a-fA-F]+):\s+(?:(?:[0-9a-fA-F]{2,8})\s+)+\S.*$')
def next_pc(target):
    hits = [i for i, line in enumerate(lines) if target in line]
    if not hits:
        raise SystemExit(f"missing {target} call/reference in linked main")
    # The first pair is in CoreMark's zero-iteration calibration branch.
    # ITERATIONS=100 makes that branch unreachable; the final pair brackets
    # the actual benchmark loop.
    for line in lines[hits[-1] + 1:]:
        m = insn.match(line)
        if m:
            return int(m.group(1), 16)
    raise SystemExit(f"could not locate instruction following {target}")
begin = next_pc('<start_time>')
end = int(insn.match([s for s in lines if '<stop_time>' in s][-1]).group(1),16)
if begin >= end:
    raise SystemExit(f"invalid ROI: begin={begin:#x}, end={end:#x}")
Path(sys.argv[2]).write_text(f"begin_pc=0x{begin:x}\nend_pc=0x{end:x}\ninterval=inclusive\n")
print(f"ROI [0x{begin:x}, 0x{end:x}]")
PYCODE
file "$out/coremark-$case_name"
sha256sum "$out/coremark-$case_name"
cat "$out/coremark-$case_name.roi"
