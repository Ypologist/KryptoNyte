#!/usr/bin/env bash
# Use a fresh log directory. The executable is a two-core terrace-hart build.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
sim=${1:?usage: run.sh sim fw_jump.bin Image built-dir case logs [--direct]}
fw=${2:?firmware}; image=${3:?Image}; root=${4:?built-dir}
name=${5:?gzu or gzu-validation}; out=${6:?logs}
case "$name" in gzu|gzu-validation) ;; *) exit 2;; esac
args=()
case "${7:-}" in '') ;; --direct) args+=(--direct);; *) exit 2;; esac
exe="$root/coremark-$name"
read_pc() {
    local pc; pc=$(sed -n "s/^$1=//p" "$exe.roi")
    [[ $pc =~ ^0x[0-9a-f]+$ ]] || exit 2
    echo "$pc"
}
begin=$(read_pc begin_pc); end=$(read_pc end_pc)
grep -qx interval=inclusive "$exe.roi"
cmp "$exe" "$root/$name/root/bin/coremark"
mkdir "$out"
sha256sum "$sim" "$fw" "$image" "$root/$name/"{machine.dtb,initrd} "$exe" >"$out/inputs"
bash "$here/../boot.sh" "$sim" "$fw" "$image" "$root/$name" "$out" \
    --user-region "$begin" "$end" "${args[@]}"
bash "$here/check.sh" "$name" "$out" "${args[@]}"
echo 0 >"$out/pass.rc"
