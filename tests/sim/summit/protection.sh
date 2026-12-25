#!/usr/bin/env bash
set -euo pipefail
src=$(cd "$(dirname "$0")/../../../rtl/SummitNyte/rv64gc/src/test/resources" && pwd)
sim=$(realpath "$1")
mkdir -p "$2"
cd "$2"
clang --target=riscv64-unknown-elf -march=rv64gc -mabi=lp64d -c "$src/pmp.S" -o pmp.o
ld.lld -T "$src/pmp.ld" pmp.o -o pmp.elf
timeout 10 spike -m256 --isa=rv64gc --priv=msu --log-commits --log=pmp.ref pmp.elf
for w in 0 5; do
    "$sim" --elf pmp.elf --wait "$w" --cycles 30000 --spike pmp.ref 2>"pmp-$w.log"
    grep -q 'traps=4 ' "pmp-$w.log"
    grep -q 'cause=5 tval=80002000' "pmp-$w.log"
    grep -q 'cause=5 tval=80003008' "pmp-$w.log"
    grep -q 'cause=7 tval=80000000' "pmp-$w.log"
    grep -E 'matched=|cycles=' "pmp-$w.log"
done
