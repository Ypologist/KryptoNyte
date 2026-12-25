#!/usr/bin/env bash
set -euo pipefail
src=$(cd "$(dirname "$0")/../../../rtl/SummitNyte/rv64gc/src/test/resources" && pwd)
mkdir -p "$1"
out=$(realpath "$1")
shift
clang --target=riscv64-unknown-elf -march=rv64gc -mabi=lp64d -c "$src/fma.S" -o "$out/fma.o"
ld.lld -T "$src/link.ld" "$out/fma.o" -o "$out/fma.elf"
timeout 10 spike -m256 --isa=rv64gc --priv=msu --log-commits --log="$out/ref" "$out/fma.elf"
for sim; do
    for w in 0 5; do
        dst="$out/$(basename "$sim")-$w"
        "$sim" --elf "$out/fma.elf" --spike "$out/ref" --trace "$dst.trace" --wait "$w" --cycles 300000 2>"$dst.log"
        grep -q 'traps=1 ' "$dst.log"
        grep -E 'matched=|cycles=|^floating ' "$dst.log"
    done
done
