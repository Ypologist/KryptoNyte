#!/usr/bin/env bash
# First argument is the extended hart, second the Sv39-only control.
set -euo pipefail
sim=$(cd "$(dirname "$0")";pwd)
src="$sim/../../../rtl/SummitNyte/rv64gc/src/test/resources/sv48-faults.S"
wide=$1
short=$2
out=$3
mkdir -p "$out"
build_guest() {
    local name=$1
    shift
    clang --target=riscv64-unknown-elf -march=rv64gc -mabi=lp64d -nostdlib \
        -fuse-ld=lld -Wl,-T,"$sim/workloads/link.ld" "$src" "$@" -o "$out/$name.elf"
}
build_guest wide
build_guest short -DSV39_ONLY
spike -m256 --isa=rv64gc --priv=msu --log-commits --log="$out/wide.spike" "$out/wide.elf"
pc=$(riscv64-unknown-elf-nm "$out/wide.elf" |awk '$3=="invalid_store"{print $1}'|sed 's/^0*//')
test -n "$pc"
for w in 0 5;do
    log="$out/wide-$w.log"
    "$wide" --elf "$out/wide.elf" --wait "$w" --cycles 30000 --traps 4 \
        --spike "$out/wide.spike" 2>"$log"
    grep -F 'pc=800000000000 cause=c tval=800000000000' "$log"
    grep -F "pc=$pc cause=f tval=8000000000" "$log"
    grep -E '^matched=94$' "$log"
    grep -E '^hart=0 .* retired=94 traps=2 .* exit=1 ' "$log"
    # Spike implements Sv48. Check the negative WARL path only on the
    # narrow implementation, with explicit successful guest completion.
    log="$out/short-$w.log"
    "$short" --elf "$out/short.elf" --wait "$w" --cycles 30000 --traps 1 2>"$log"
    grep -E '^hart=0 .* traps=0 .* exit=1 ' "$log"
done
