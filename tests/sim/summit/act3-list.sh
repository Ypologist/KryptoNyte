#!/usr/bin/env bash
set -euo pipefail
root=$(realpath "$1")
out=$(realpath -m "$2")
mkdir -p "$out"
plugin="$root/riscof-plugins/rv64"
cat > "$out/config.ini" <<EOF
[RISCOF]
ReferencePlugin=sail_cSim
ReferencePluginPath=$plugin/sail_cSim
DUTPlugin=spike_simple
DUTPluginPath=$plugin/spike_simple

[spike_simple]
pluginpath=$plugin/spike_simple
ispec=$plugin/spike_simple/spike_simple_isa.yaml
pspec=$plugin/spike_simple/spike_simple_platform.yaml
target_run=1

[sail_cSim]
pluginpath=$plugin/sail_cSim
EOF
riscof testlist --suite "$root/riscv-test-suite" --env "$root/riscv-test-suite/env" \
  --config "$out/config.ini" --work-dir "$out/list"
