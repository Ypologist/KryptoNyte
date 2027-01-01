#!/usr/bin/env bash
set -euo pipefail
d=$(cd "$(dirname "$0")";pwd)
mkdir "$2";cd "$2"
python3 -B "$d/chase.py" "$1"
clang --target=riscv64-unknown-elf -march=rv64gc -mabi=lp64d -mcmodel=medany -mno-relax \
  -fuse-ld=lld -nostdlib -Wl,-T,"$d/../link.ld" "$d/../start.S" "$d/chase.S" -o kernel.elf
riscv64-unknown-elf-objcopy -O binary -j .text kernel.elf text.bin
spike -m256 --isa=rv64gc --priv=msu --log-commits --log=reference kernel.elf
sha256sum links.inc kernel.elf reference text.bin >prepared.sha
clang --version >compiler
