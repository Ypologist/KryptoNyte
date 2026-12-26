#!/usr/bin/env bash
# boot.sh SIM FW_JUMP.BIN IMAGE DIRECTORY-WITH-DTB-AND-INITRD LOG-DIR
set -euo pipefail
mkdir -p "$5"
"$1" "${@:6}" --boot "$2" "$3" "$4/machine.dtb" --initrd "$4/initrd" --harts 2 \
  --cycles 1500000000 --progress 5000000 --traps 80 --tick 4 \
  --on '# ' $'echo SUMMIT_SHELL_$((6*7))_OK\n' --until SUMMIT_SHELL_42_OK \
  >"$5/uart" 2>"$5/harts"
for marker in 'OpenSBI v' 'Linux version ' 'Online CPUs 0-1' \
  'Pinned CPU0 status 0 CPU1 status 0' 'Both integer and FP checks passed' 'SUMMIT_SHELL_42_OK'; do
  grep -F "$marker" "$5/uart"
done
if [[ -x "$4/root/bin/matrix" ]]; then
    grep -F 'Matrix 0 status 0 Matrix 1 status 0' "$5/uart"
    grep -F 'BusyBox gzip round trip passed' "$5/uart"
fi
