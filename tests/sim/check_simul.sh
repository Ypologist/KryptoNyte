#!/usr/bin/env bash
# Compile the control, generate independent Spike references, then exercise SMT.
set -euo pipefail
cd "$(dirname "$0")/../.."
sim=tests/sim
project=rtl/SimulNyte/rv32i
suite=tests/output/conformance/drain
fixtures=rtl/DeepNyte/rv32i/target/drain
mode=simul
variant=()
if [[ ${1:-} == --solo-mode ]]; then
  mode=solo
  variant=(--solo-mode)
  shift
fi
if [[ $# == 0 ]]; then
  "$sim/check_window.sh" drain
elif [[ $# != 1 || $1 != --reuse-drain ]]; then
  echo "Usage: $0 [--reuse-drain]" >&2
  exit 2
fi
mkdir -p "$project/target"
out=$(mktemp -d "$project/target/check.XXXXXXXX")
echo "SimulNyte evidence in $out"
for n in 1 2 4; do
  "$sim/build_simul.sh" "$n" "$mode"
  rtl="$project/generated/$mode$n/RiscvSimul.sv"
  [[ $(grep -Ec '^  SimulLane ' "$rtl") == 4 ]]
  [[ $(grep -Ec '^  D7Context ' "$rtl") == "$n" ]]
  python3 "$sim/smt_reference.py" "$suite" "$sim/build" "$out/solo$n" "$n" --solo "${variant[@]}"
done
(cd "$project" && sbt test)
for n in 2 4; do
  python3 "$sim/smt_reference.py" "$suite" "$sim/build" "$out/all$n" "$n" "${variant[@]}"
done
programs=(speculation pairs rob_wrap width_stress)
for n in 1 2 4; do
  for wait in 0 6; do
    for first in $(seq 0 "$n" 3); do
      batch="$out/direct-$n-$wait-$first"
      mkdir "$batch"
      args=()
      for ((h=0; h<n; h++)); do
        args+=(--elf "$fixtures/${programs[first+h]}.elf")
      done
      "$sim/build/$mode${n}_sim" --out "$batch" --wait-cycles "$wait" \
        --events "$batch/events" "${args[@]}"
      for ((h=0; h<n; h++)); do
        name="$fixtures/${programs[first+h]}"
        cmp "$name.ref" "$batch/h$h.sig"
        python3 "$sim/smt_records.py" "$batch" "$h" "$name.spike" "$name.elf" "$wait" "$n"
        if [[ $n == 1 && $mode == simul ]]; then cmp "$name.$wait.trace" "$batch/h$h.trace"; fi
      done
    done
  done
done
python3 - "$out" <<'PY'
import sys
from pathlib import Path

root = Path(sys.argv[1])
for n in (2, 4):
    for wait in (0, 6):
        directory = root / f"direct-{n}-{wait}-0"
        stats = dict(s.split("=") for s in (directory / "stats.txt").read_text().splitlines()[0].split())
        mixed = 0
        for line in (directory / "events").read_text().splitlines()[1:]:
            winners = {lane.split(":")[0] for lane in line.split()[1].split(",") if lane != "-"}
            mixed += len(winners) > 1
        if not mixed or mixed != int(stats["mixed"]) or not int(stats["contested"]):
            raise ValueError(f"Missing mixed issue or contention at {directory}")
        print(n, wait, mixed, "mixed-hart cycles,", stats["contested"], "contested cycles")
PY
echo "SimulNyte ($mode) passed 240 solo, 480 concurrent and 24 directed hart-runs."
