#!/usr/bin/env bash
set -euo pipefail
d=$(cd "$(dirname "$0")";pwd)
s=$(cd "$1";pwd)
test "$(git -C "$s" rev-parse HEAD)" = 5d565d916cad47bf09a2fa7432bf8e5fa95446ec
test -z "$(git -C "$s" status --porcelain -- CG common sys)"
mkdir "$3";cd "$3"
python3 -B "$d/cg.py" "$s" "$2"
gcc -O2 -std=gnu11 -ffp-contract=off -I. -I"$s/common" capture.c \
  "$s"/common/{c_randdp.c,c_print_results.c,c_timers.c,wtime.c} -lm -o native
./native >native.log
if test "$2" = 1400;then grep -i 'verification successful' native.log;fi
python3 -B "$d/cg.py" verify |tee shape
clang --target=riscv64-unknown-elf -march=rv64gc -mabi=lp64d -mcmodel=medany -mno-relax -O3 \
  -ffp-contract=off -I. -fuse-ld=lld -nostdlib -Wl,-T,"$d/../link.ld" \
  "$d/../start.S" input.S "$d/product.c" -o kernel.elf
riscv64-unknown-elf-size kernel.elf
spike -m256 --isa=rv64gc --priv=msu --log-commits --log=reference kernel.elf
sha256sum kernel.elf reference *.bin loop.inc native >prepared.sha
clang --version >compiler
gcc --version >>compiler
