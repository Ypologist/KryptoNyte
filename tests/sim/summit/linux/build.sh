#!/usr/bin/env bash
# Arguments are an output directory and a static RV64GC BusyBox binary.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
out=$(realpath -m "$1")
mkdir -p "$out/root"/{bin,dev,proc,sys,tmp}
install -m755 "$2" "$out/root/bin/busybox"
install -m755 "$here/init" "$out/root/init"
cd "$out"
for app in sh mount cat; do ln -sfn busybox "root/bin/$app"; done
clang --target=riscv64-unknown-elf -march=rv64gc -mabi=lp64d -nostdlib -c "$here/hart.S" -o hart.o
ld.lld -m elf64lriscv -static hart.o -o root/bin/hart
if [[ ${EXTENDED:-0} == 1 ]]; then
  clang --target=riscv64-unknown-elf -O2 -ffp-contract=fast -march=rv64gc -mabi=lp64d \
    -fno-builtin -nostdlib -static -fuse-ld=lld "$here/matrix.c" -o root/bin/matrix
else
  rm -f root/bin/matrix
fi
(cd root; find . -print0 | LC_ALL=C sort -z | cpio --null -o -H newc --owner=0:0 --reproducible) >initrd
end=$(printf '%08x' "$((0x88000000+$(stat -c%s initrd)))")
sed "/linux,initrd-end/s/0x88000000/0x$end/" "$here/platform.dts" > machine.dts
dtc -I dts -O dtb -o machine.dtb machine.dts
sha256sum machine.dtb initrd root/bin/hart root/bin/busybox
