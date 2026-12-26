#!/usr/bin/env bash
# Count just the U-mode timer interval of a Linux GU100 image on Spike.
# Reuse linux.ld's load addresses. The machine shim checks the exit status.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
image=$(realpath "${1:?usage: spike-user.sh path/to/coremark-gzu[-validation]}")
scratch=$(mktemp -d)
trap 'rm -f "$scratch/"{user.bin,probe.ld,probe.elf}; rmdir "$scratch"' EXIT
cd "$scratch"
riscv64-unknown-elf-objcopy -O binary "$image" user.bin
cat >probe.ld <<'LINK'
OUTPUT_ARCH(riscv)
ENTRY(_start)
SECTIONS {
    .user 0x2800000 : { *(.user) }
    .text 0x80000000 : { *(.text.init) }
    .tohost : { *(.tohost) }
}
LINK
clang --target=riscv64-unknown-elf -march=rv64gc -mabi=lp64d -nostdlib -fuse-ld=lld \
      -Wl,-T,probe.ld "$here/spike-user.S" -o probe.elf
pc() {
    local value; value=$(sed -n "s/^$1=//p" "$image.roi")
    [[ $value =~ ^0x[0-9a-f]+$ ]] || exit 2
    printf '0x%016x' "$value"
}
first=$(pc begin_pc); last=$(pc end_pc)
sha256sum "$image" user.bin
spike --isa=rv64gc --priv=msu -m0x2800000:0x400000,0x80000000:0x400000 \
      --log-commits --log=/dev/stdout probe.elf |
awk -v first="$first" -v last="$last" '
  $1=="core" && $2=="0:" && $3==0 {
    if($4==first) {started++; live=1}
    if(live) timed++
    if($4==last) {ended++; live=0}
  }
  END {
    if(started!=1 || ended!=1 || live || timed<1) exit 1
    printf("user reference start=%s stop=%s timed=%d\n",first,last,timed)
  }'
