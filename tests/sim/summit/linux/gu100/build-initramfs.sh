#!/usr/bin/env bash
# Add exactly one selected CoreMark ELF to a copy of the existing Summit root.
set -euo pipefail
here=$(cd -- "$(dirname -- "$0")" && pwd)
base=${1:?usage: build-initramfs.sh existing-root gzu|gzu-validation out-dir}
case_name=${2:?case required}
out=${3:?output directory required}
case "$case_name" in gzu|gzu-validation) ;; *) echo "unknown case: $case_name" >&2; exit 2;; esac
base=$(realpath "$base"); out=$(realpath -m "$out")
[[ -x "$base/bin/busybox" && -x "$base/init" ]] || { echo "existing-root must contain bin/busybox and init" >&2; exit 1; }
exe=$(realpath "$(dirname "$out")/coremark-$case_name")
[[ -x "$exe" ]] || { echo "missing executable: $exe (run build-coremark.sh first)" >&2; exit 1; }
mkdir -p "$out"; mkdir "$out/root"
cp -a "$base/." "$out/root/"
install -m755 "$exe" "$out/root/bin/coremark"
python3 - "$out/root/init" <<'PYCODE'
from pathlib import Path
import sys
p = Path(sys.argv[1])
s = p.read_text()
old = 'exec /bin/sh -i\n'
if s.count(old) != 1:
    raise SystemExit(f"expected one existing final shell exec; found {s.count(old)}")
new = '''/bin/coremark
coremark_status=$?
echo "Linux CoreMark exit $coremark_status"
exec /bin/sh -i
'''
p.write_text(s.replace(old, new))
p.chmod(0o755)
PYCODE
# Keep archive metadata stable across reruns, including the modified root dirs.
touch -r "$base/init" "$out/root/init" "$out/root/bin/coremark"
while IFS= read -r -d '' dir; do
  rel=${dir#"$out/root"}
  touch -r "$base$rel" "$dir"
done < <(find "$out/root" -type d -print0)
(cd "$out/root"; find . -print0 | LC_ALL=C sort -z | cpio --null -o -H newc --owner=0:0 --reproducible) > "$out/initrd"
dts_source="$(dirname "$base")/machine.dts"
[[ -f "$dts_source" ]] || { echo "missing companion DTS: $dts_source" >&2; exit 1; }
cp "$dts_source" "$out/machine.dts"
initrd_end=$((0x88000000 + $(stat -c%s "$out/initrd")))
python3 - "$out/machine.dts" "$initrd_end" <<'PYCODE'
from pathlib import Path
import re, sys
p = Path(sys.argv[1])
s = p.read_text()
pattern = r'(linux,initrd-end\s*=\s*<\s*0x[0-9a-fA-F]+\s+)0x[0-9a-fA-F]+'
s, count = re.subn(pattern, lambda m: m.group(1) + f"0x{int(sys.argv[2]):08x}", s)
if count != 1:
    raise SystemExit(f"expected one linux,initrd-end property; found {count}")
p.write_text(s)
PYCODE
dtc -I dts -O dtb -o "$out/machine.dtb" "$out/machine.dts"
sha256sum "$out/machine.dtb" "$out/initrd" "$out/root/bin/hart" "$out/root/bin/busybox" "$out/root/bin/coremark"
