#!/usr/bin/env bash
set -euo pipefail
root=$(cd "$(dirname "$0")/../../.." && pwd)
python3 "$root/rtl/SummitNyte/rv64gc/prepare.py"
cd "$root/rtl/DeepNyte/rv32i"
sbt -Ddeep.fp=true 'runMain scabook.riscv.GenerateDeepFp'
