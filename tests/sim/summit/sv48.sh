#!/usr/bin/env bash
# Run the same four-level guest under the functional reference and Terrace48.
set -euo pipefail
sim=$(cd "$(dirname "$0")";pwd)
fixture="$sim/../../../rtl/SummitNyte/rv64gc/src/test/resources"
exe=$1;out=$2
mkdir -p "$out"
clang --target=riscv64-unknown-elf -march=rv64gc -mabi=lp64d -c "$fixture/sv48.S" -o "$out/guest.o"
ld.lld -T "$sim/workloads/link.ld" "$out/guest.o" -o "$out/guest.elf"
spike -m256 --isa=rv64gc --priv=msu --log-commits --log="$out/guest.spike" "$out/guest.elf"
pc=$(riscv64-unknown-elf-nm "$out/guest.elf" |awk '$3=="noncanonical_load"{print $1}'|sed 's/^0*//')
test -n "$pc"
for wait in 0 5;do
 log="$out/wait-$wait.log"
 "$exe" --elf "$out/guest.elf" --cycles 70000 --wait "$wait" --spike "$out/guest.spike" --traps 5 2>"$log"
 grep -F "pc=$pc cause=d tval=1000000000000" "$log"
 grep -F "pc=200000001008 cause=d tval=100000000000" "$log"
 grep -E '^hart=0 .* traps=2 .* exit=1 ' "$log"
 grep -E '^matched=[1-9][0-9]*$' "$log"
done
