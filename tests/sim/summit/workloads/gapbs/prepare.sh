#!/usr/bin/env bash
# Build a serial GAPBS traversal from a local upstream checkout.
set -euo pipefail
if [[ $# != 4 ]]; then
  echo "usage: bash prepare.sh GAPBS RV64_LINUX_INCLUDE N OUTPUT" >&2
  exit 2
fi
export LC_ALL=C
unset PYTHONOPTIMIZE
d=$(cd "$(dirname "$0")";pwd)
src=$(cd "$1";pwd)
h=$(cd "$2";pwd)
n=$3
case "$n" in 256|2048|8192) ;; *) echo 'choose 256, 2048 or 8192 vertices' >&2;exit 2;;esac
rev=941462c7c42e786e4e006a9211b0576ef78d23f7
test "$(git -C "$src" rev-parse HEAD)" = "$rev"
test -z "$(git -C "$src" status --porcelain -- src)"
test -f "$h/c++/15/riscv64-linux-gnu/bits/c++config.h"
mkdir "$4";cd "$4"
python3 -B "$d/data.py" "$n" |tee manifest
opts=(-std=c++17 -I. "-I$src/src" -O3 -ffunction-sections -fdata-sections)
g++ "${opts[@]}" -Wl,--gc-sections "$src/src/bfs.cc" -o upstream
./upstream -f graph.el -s -r 0 -n 1 -v |tee official-native.log
g++ "${opts[@]}" -Wl,--gc-sections "$d/driver.cc" -o native
./native >answer.inc
target=(--target=riscv64-unknown-elf -march=rv64gc -mabi=lp64d -mcmodel=medany -mno-relax)
cxx=(-nostdinc++ -isystem "$h/c++/15" -isystem "$h/c++/15/riscv64-linux-gnu" -isystem "$h"
     -D_GNU_SOURCE -D__linux__ -fno-builtin -fno-rtti -fignore-exceptions -fno-threadsafe-statics -nostdlib)
clang "${target[@]}" -c "$d/../start.S" -o start.o
clang++ "${target[@]}" "${cxx[@]}" "${opts[@]}" -flto -Xlinker --mllvm=-mattr=+m,+a,+f,+d,+c \
  -DGUEST -fuse-ld=lld -Wl,--gc-sections -Wl,-T,"$d/../link.ld" start.o "$d/driver.cc" "$d/runtime.cc" -o kernel.elf
riscv64-unknown-elf-size kernel.elf
sha256sum graph.el graph.inc answer.inc kernel.elf >>manifest
python3 -B "$d/verify.py"
spike -m256 --isa=rv64gc --priv=msu --log-commits --log=reference kernel.elf
sha256sum reference native upstream official-native.log manifest >prepared.sha
git -C "$src" rev-parse HEAD >revision
clang++ --version >compiler
g++ --version >>compiler
