#!/usr/bin/env bash
# GAPBS checkout, RV64 Linux headers, PR or SSSP, graph size, new output.
set -euo pipefail
d=$(cd "$(dirname "$0")";pwd)
s=$(cd "$1";pwd)
h=$(cd "$2";pwd)
case "$3" in PR|SSSP) ;; *) exit 2;; esac
case "$4" in 256|2048|8192) ;; *) exit 2;; esac
test "$(git -C "$s" rev-parse HEAD)" = 941462c7c42e786e4e006a9211b0576ef78d23f7
test -z "$(git -C "$s" status --porcelain -- src)"
mkdir "$5";cd "$5"
python3 -B "$d/../gapbs/data.py" "$4" >shape
opt=(-std=c++17 -I. "-I$s/src" "-D$3" -O3 -ffp-contract=off -ffunction-sections -fdata-sections)
g++ "${opt[@]}" -Wl,--gc-sections "$d/graph.cpp" -o native
./native >native.log
test -s answer.inc
python3 -B "$d/oracle.py" "$3" .
target=(--target=riscv64-unknown-elf -march=rv64gc -mabi=lp64d -mcmodel=medany -mno-relax)
cxx=(-nostdinc++ -isystem "$h/c++/15" -isystem "$h/c++/15/riscv64-linux-gnu" -isystem "$h"
     -D_GNU_SOURCE -D__linux__ -fno-builtin -fno-rtti -fno-exceptions -fno-threadsafe-statics -nostdlib)
clang "${target[@]}" -c "$d/../start.S" -o start.o
clang++ "${target[@]}" "${cxx[@]}" "${opt[@]}" -flto -Xlinker --mllvm=-mattr=+m,+a,+f,+d,+c \
  -DGUEST -fuse-ld=lld -Wl,--gc-sections -Wl,-T,"$d/../link.ld" start.o "$d/graph.cpp" "$d/../gapbs/runtime.cc" "$d/extra.cc" -o kernel.elf
riscv64-unknown-elf-size kernel.elf
spike -m256 --isa=rv64gc --priv=msu --log-commits --log=reference kernel.elf
sha256sum graph.el graph.inc answer.inc kernel.elf reference native >prepared.sha
clang++ --version >compiler
g++ --version >>compiler
