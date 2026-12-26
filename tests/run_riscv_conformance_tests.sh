#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
REPO_ROOT=$(dirname "$SCRIPT_DIR")

if [[ -f "$REPO_ROOT/.devcontainer/dev_env.sh" ]]; then
  # shellcheck disable=SC1091
  source "$REPO_ROOT/.devcontainer/dev_env.sh"
fi

RISCV_ARCH_TEST_ROOT=${RISCV_ARCH_TEST_ROOT:-$REPO_ROOT/.venv/tools/riscv-conformance/riscv-arch-test}
RISCV_PLUGIN_ROOT=${RISCV_PLUGIN_ROOT:-}
PLUGIN_ROOT=""
BASE_SUITE_I=""
BASE_SUITE_M=""
ENV_ROOT=""
ARCH_TEST_LAYOUT=""

# Define supported configurations.
# Format: <processor_name>|<dut_name>|<sim_build_script>|<sim_binary>|<isa_yaml>|<platform_yaml>|<rtl_top>|<rtl_task>|<feature_set>
# feature_set can be: 'i', 'zmmul', 'im'

AVAILABLE_PROCESSORS=(
  "deepnyte|deepnyte|sim/build_issue_sim.sh|deep_sim|zeronyte/zeronyte_isa.yaml|zeronyte/zeronyte_platform.yaml|rtl/DeepNyte/rv32i/generated/RiscvSpeculative.sv|runMain scabook.riscv.GenerateDeep|i"
  "retimed|deepnyte|sim/build_issue_sim.sh|retimed_sim|zeronyte/zeronyte_isa.yaml|zeronyte/zeronyte_platform.yaml|rtl/DeepNyte/rv32i/generated/retimed/RiscvSpeculative.sv|runMain scabook.riscv.GenerateDeep retimed|i"
  "credit|deepnyte|sim/build_issue_sim.sh|credit_sim|zeronyte/zeronyte_isa.yaml|zeronyte/zeronyte_platform.yaml|rtl/DeepNyte/rv32i/generated/credit/RiscvSpeculative.sv|runMain scabook.riscv.GenerateDeep credit|i"
  "names72|deepnyte|sim/build_issue_sim.sh|names72_sim|zeronyte/zeronyte_isa.yaml|zeronyte/zeronyte_platform.yaml|rtl/DeepNyte/rv32i/generated/names72/RiscvSpeculative.sv|runMain scabook.riscv.GenerateDeep names72|i"
  "names76|deepnyte|sim/build_issue_sim.sh|names76_sim|zeronyte/zeronyte_isa.yaml|zeronyte/zeronyte_platform.yaml|rtl/DeepNyte/rv32i/generated/names76/RiscvSpeculative.sv|runMain scabook.riscv.GenerateDeep names76|i"
  "drain|deepnyte|sim/build_issue_sim.sh|drain_sim|zeronyte/zeronyte_isa.yaml|zeronyte/zeronyte_platform.yaml|rtl/DeepNyte/rv32i/generated/drain/RiscvSpeculative.sv|runMain scabook.riscv.GenerateDeep drain|i"
  "stream|deepnyte|sim/build_issue_sim.sh|stream_sim|zeronyte/zeronyte_isa.yaml|zeronyte/zeronyte_platform.yaml|rtl/DeepNyte/rv32i/generated/stream/RiscvSpeculative.sv|runMain scabook.riscv.GenerateDeep stream|i"
  "sustained|deepnyte|sim/build_issue_sim.sh|sustained_sim|zeronyte/zeronyte_isa.yaml|zeronyte/zeronyte_platform.yaml|rtl/DeepNyte/rv32i/generated/sustained/RiscvSpeculative.sv|runMain scabook.riscv.GenerateDeep sustained|i"
  "btb|deepnyte|sim/build_issue_sim.sh|btb_sim|zeronyte/zeronyte_isa.yaml|zeronyte/zeronyte_platform.yaml|rtl/DeepNyte/rv32i/generated/btb/RiscvSpeculative.sv|runMain scabook.riscv.GenerateDeep btb|i"
  "btbif|deepnyte|sim/build_issue_sim.sh|btbif_sim|zeronyte/zeronyte_isa.yaml|zeronyte/zeronyte_platform.yaml|rtl/DeepNyte/rv32i/generated/btbif/RiscvSpeculative.sv|runMain scabook.riscv.GenerateDeep btbif|i"
  "ras|deepnyte|sim/build_issue_sim.sh|ras_sim|zeronyte/zeronyte_isa.yaml|zeronyte/zeronyte_platform.yaml|rtl/DeepNyte/rv32i/generated/ras/RiscvSpeculative.sv|runMain scabook.riscv.GenerateDeep ras|i"
  "stack|deepnyte|sim/build_issue_sim.sh|stack_sim|zeronyte/zeronyte_isa.yaml|zeronyte/zeronyte_platform.yaml|rtl/DeepNyte/rv32i/generated/stack/RiscvSpeculative.sv|runMain scabook.riscv.GenerateDeep stack|i"
  "ahead|deepnyte|sim/build_issue_sim.sh|ahead_sim|zeronyte/zeronyte_isa.yaml|zeronyte/zeronyte_platform.yaml|rtl/DeepNyte/rv32i/generated/ahead/RiscvSpeculative.sv|runMain scabook.riscv.GenerateDeep ahead|i"
  "relay|deepnyte|sim/build_issue_sim.sh|relay_sim|zeronyte/zeronyte_isa.yaml|zeronyte/zeronyte_platform.yaml|rtl/DeepNyte/rv32i/generated/relay/RiscvSpeculative.sv|runMain scabook.riscv.GenerateDeep relay|i"
  "tag|deepnyte|sim/build_issue_sim.sh|tag_sim|zeronyte/zeronyte_isa.yaml|zeronyte/zeronyte_platform.yaml|rtl/DeepNyte/rv32i/generated/tag/RiscvSpeculative.sv|runMain scabook.riscv.GenerateDeep tag|i"
  "coupled|deepnyte|sim/build_issue_sim.sh|coupled_sim|zeronyte/zeronyte_isa.yaml|zeronyte/zeronyte_platform.yaml|rtl/DeepNyte/rv32i/generated/coupled/RiscvSpeculative.sv|runMain scabook.riscv.GenerateDeep coupled|i"
  "scout|deepnyte|sim/build_issue_sim.sh|scout_sim|zeronyte/zeronyte_isa.yaml|zeronyte/zeronyte_platform.yaml|rtl/DeepNyte/rv32i/generated/scout/RiscvSpeculative.sv|runMain scabook.riscv.GenerateDeep scout|i"
  "tagwatch|deepnyte|sim/build_issue_sim.sh|tagwatch_sim|zeronyte/zeronyte_isa.yaml|zeronyte/zeronyte_platform.yaml|rtl/DeepNyte/rv32i/generated/tagwatch/RiscvSpeculative.sv|runMain scabook.riscv.GenerateDeep tagwatch|i"
  "tandem|deepnyte|sim/build_issue_sim.sh|tandem_sim|zeronyte/zeronyte_isa.yaml|zeronyte/zeronyte_platform.yaml|rtl/DeepNyte/rv32i/generated/tandem/RiscvSpeculative.sv|runMain scabook.riscv.GenerateDeep tandem|i"
  "checkpoint|deepnyte|sim/build_issue_sim.sh|checkpoint_sim|zeronyte/zeronyte_isa.yaml|zeronyte/zeronyte_platform.yaml|rtl/DeepNyte/rv32i/generated/checkpoint/RiscvSpeculative.sv|runMain scabook.riscv.GenerateDeep checkpoint|i"
  "prefix|deepnyte|sim/build_issue_sim.sh|prefix_sim|zeronyte/zeronyte_isa.yaml|zeronyte/zeronyte_platform.yaml|rtl/DeepNyte/rv32i/generated/prefix/RiscvSpeculative.sv|runMain scabook.riscv.GenerateDeep prefix|i"
  "fusion|deepnyte|sim/build_issue_sim.sh|fusion_sim|zeronyte/zeronyte_isa.yaml|zeronyte/zeronyte_platform.yaml|rtl/DeepNyte/rv32i/generated/fusion/RiscvSpeculative.sv|runMain scabook.riscv.GenerateDeep fusion|i"
  "fusion2|deepnyte|sim/build_issue_sim.sh|fusion2_sim|zeronyte/zeronyte_isa.yaml|zeronyte/zeronyte_platform.yaml|rtl/DeepNyte/rv32i/generated/fusion2/RiscvSpeculative.sv|runMain scabook.riscv.GenerateDeep fusion2|i"
  "indexed|deepnyte|sim/build_issue_sim.sh|indexed_sim|zeronyte/zeronyte_isa.yaml|zeronyte/zeronyte_platform.yaml|rtl/DeepNyte/rv32i/generated/indexed/RiscvSpeculative.sv|runMain scabook.riscv.GenerateDeep indexed|i"
  "d7mul|deepnyte|sim/build_issue_sim.sh|d7mul_sim|zeronyte_zmmul/zeronyte_zmmul_isa.yaml|zeronyte_zmmul/zeronyte_zmmul_platform.yaml|rtl/DeepNyte/rv32i/generated/d7mul/RiscvSpeculative.sv|runMain scabook.riscv.GenerateDeep d7mul|zmmul"
  "mul4|deepnyte|sim/build_issue_sim.sh|mul4_sim|zeronyte_zmmul/zeronyte_zmmul_isa.yaml|zeronyte_zmmul/zeronyte_zmmul_platform.yaml|rtl/DeepNyte/rv32i/generated/mul4/RiscvSpeculative.sv|runMain scabook.riscv.GenerateDeep mul4|zmmul"
  "mulflow|deepnyte|sim/build_issue_sim.sh|mulflow_sim|zeronyte_zmmul/zeronyte_zmmul_isa.yaml|zeronyte_zmmul/zeronyte_zmmul_platform.yaml|rtl/DeepNyte/rv32i/generated/mulflow/RiscvSpeculative.sv|runMain scabook.riscv.GenerateDeep mulflow|zmmul"
  "rapid|deepnyte|sim/build_issue_sim.sh|rapid_sim|zeronyte_zmmul/zeronyte_zmmul_isa.yaml|zeronyte_zmmul/zeronyte_zmmul_platform.yaml|rtl/DeepNyte/rv32i/generated/rapid/RiscvSpeculative.sv|runMain scabook.riscv.GenerateDeep rapid|zmmul"
  "swift|deepnyte|sim/build_issue_sim.sh|swift_sim|zeronyte_zmmul/zeronyte_zmmul_isa.yaml|zeronyte_zmmul/zeronyte_zmmul_platform.yaml|rtl/DeepNyte/rv32i/generated/swift/RiscvSpeculative.sv|runMain scabook.riscv.GenerateDeep swift|zmmul"
  "pstack|deepnyte|sim/build_issue_sim.sh|pstack_sim|zeronyte_zmmul/zeronyte_zmmul_isa.yaml|zeronyte_zmmul/zeronyte_zmmul_platform.yaml|rtl/DeepNyte/rv32i/generated/pstack/RiscvSpeculative.sv|runMain scabook.riscv.GenerateDeep pstack|zmmul"
  "pahead|deepnyte|sim/build_issue_sim.sh|pahead_sim|zeronyte_zmmul/zeronyte_zmmul_isa.yaml|zeronyte_zmmul/zeronyte_zmmul_platform.yaml|rtl/DeepNyte/rv32i/generated/pahead/RiscvSpeculative.sv|runMain scabook.riscv.GenerateDeep pahead|zmmul"
  "ptag|deepnyte|sim/build_issue_sim.sh|ptag_sim|zeronyte_zmmul/zeronyte_zmmul_isa.yaml|zeronyte_zmmul/zeronyte_zmmul_platform.yaml|rtl/DeepNyte/rv32i/generated/ptag/RiscvSpeculative.sv|runMain scabook.riscv.GenerateDeep ptag|zmmul"
  "plink|deepnyte|sim/build_issue_sim.sh|plink_sim|zeronyte_zmmul/zeronyte_zmmul_isa.yaml|zeronyte_zmmul/zeronyte_zmmul_platform.yaml|rtl/DeepNyte/rv32i/generated/plink/RiscvSpeculative.sv|runMain scabook.riscv.GenerateDeep plink|zmmul"
  "pqueue|deepnyte|sim/build_issue_sim.sh|pqueue_sim|zeronyte_zmmul/zeronyte_zmmul_isa.yaml|zeronyte_zmmul/zeronyte_zmmul_platform.yaml|rtl/DeepNyte/rv32i/generated/pqueue/RiscvSpeculative.sv|runMain scabook.riscv.GenerateDeep pqueue|zmmul"
  "ptwin|deepnyte|sim/build_issue_sim.sh|ptwin_sim|zeronyte_zmmul/zeronyte_zmmul_isa.yaml|zeronyte_zmmul/zeronyte_zmmul_platform.yaml|rtl/DeepNyte/rv32i/generated/ptwin/RiscvSpeculative.sv|runMain scabook.riscv.GenerateDeep ptwin|zmmul"
  "pslice|deepnyte|sim/build_issue_sim.sh|pslice_sim|zeronyte_zmmul/zeronyte_zmmul_isa.yaml|zeronyte_zmmul/zeronyte_zmmul_platform.yaml|rtl/DeepNyte/rv32i/generated/pslice/RiscvSpeculative.sv|runMain scabook.riscv.GenerateDeep pslice|zmmul"
  "pburst|deepnyte|sim/build_issue_sim.sh|pburst_sim|zeronyte_zmmul/zeronyte_zmmul_isa.yaml|zeronyte_zmmul/zeronyte_zmmul_platform.yaml|rtl/DeepNyte/rv32i/generated/pburst/RiscvSpeculative.sv|runMain scabook.riscv.GenerateDeep pburst|zmmul"
  "pfinish|deepnyte|sim/build_issue_sim.sh|pfinish_sim|zeronyte_zmmul/zeronyte_zmmul_isa.yaml|zeronyte_zmmul/zeronyte_zmmul_platform.yaml|rtl/DeepNyte/rv32i/generated/pfinish/RiscvSpeculative.sv|runMain scabook.riscv.GenerateDeep pfinish|zmmul"
  "carry64|deepnyte|sim/build_issue_sim.sh|carry64_sim|zeronyte_zmmul/zeronyte_zmmul_isa.yaml|zeronyte_zmmul/zeronyte_zmmul_platform.yaml|rtl/DeepNyte/rv32i/generated/carry64/RiscvSpeculative.sv|runMain scabook.riscv.GenerateDeep carry64|zmmul"
  "launch64|deepnyte|sim/build_issue_sim.sh|launch64_sim|zeronyte_zmmul/zeronyte_zmmul_isa.yaml|zeronyte_zmmul/zeronyte_zmmul_platform.yaml|rtl/DeepNyte/rv32i/generated/launch64/RiscvSpeculative.sv|runMain scabook.riscv.GenerateDeep launch64|zmmul"
  "pulse64|deepnyte|sim/build_issue_sim.sh|pulse64_sim|zeronyte_zmmul/zeronyte_zmmul_isa.yaml|zeronyte_zmmul/zeronyte_zmmul_platform.yaml|rtl/DeepNyte/rv32i/generated/pulse64/RiscvSpeculative.sv|runMain scabook.riscv.GenerateDeep pulse64|zmmul"
  "surge64|deepnyte|sim/build_issue_sim.sh|surge64_sim|zeronyte_zmmul/zeronyte_zmmul_isa.yaml|zeronyte_zmmul/zeronyte_zmmul_platform.yaml|rtl/DeepNyte/rv32i/generated/surge64/RiscvSpeculative.sv|runMain scabook.riscv.GenerateDeep surge64|zmmul"
  "spark64|deepnyte|sim/build_issue_sim.sh|spark64_sim|zeronyte_zmmul/zeronyte_zmmul_isa.yaml|zeronyte_zmmul/zeronyte_zmmul_platform.yaml|rtl/DeepNyte/rv32i/generated/spark64/RiscvSpeculative.sv|runMain scabook.riscv.GenerateDeep spark64|zmmul"
  "pivot64|deepnyte|sim/build_issue_sim.sh|pivot64_sim|zeronyte_zmmul/zeronyte_zmmul_isa.yaml|zeronyte_zmmul/zeronyte_zmmul_platform.yaml|rtl/DeepNyte/rv32i/generated/pivot64/RiscvSpeculative.sv|runMain scabook.riscv.GenerateDeep pivot64|zmmul"
  "arc64|deepnyte|sim/build_issue_sim.sh|arc64_sim|zeronyte_zmmul/zeronyte_zmmul_isa.yaml|zeronyte_zmmul/zeronyte_zmmul_platform.yaml|rtl/DeepNyte/rv32i/generated/arc64/RiscvSpeculative.sv|runMain scabook.riscv.GenerateDeep arc64|zmmul"
  "bay64|deepnyte|sim/build_issue_sim.sh|bay64_sim|zeronyte_zmmul/zeronyte_zmmul_isa.yaml|zeronyte_zmmul/zeronyte_zmmul_platform.yaml|rtl/DeepNyte/rv32i/generated/bay64/RiscvSpeculative.sv|runMain scabook.riscv.GenerateDeep bay64|zmmul"
  "cove64|deepnyte|sim/build_issue_sim.sh|cove64_sim|zeronyte_zmmul/zeronyte_zmmul_isa.yaml|zeronyte_zmmul/zeronyte_zmmul_platform.yaml|rtl/DeepNyte/rv32i/generated/cove64/RiscvSpeculative.sv|runMain scabook.riscv.GenerateDeep cove64|zmmul"
  "quay64|deepnyte|sim/build_issue_sim.sh|quay64_sim|zeronyte_zmmul/zeronyte_zmmul_isa.yaml|zeronyte_zmmul/zeronyte_zmmul_platform.yaml|rtl/DeepNyte/rv32i/generated/quay64/RiscvSpeculative.sv|runMain scabook.riscv.GenerateDeep quay64|zmmul"
  "braid64|deepnyte|sim/build_issue_sim.sh|braid64_sim|zeronyte_zmmul/zeronyte_zmmul_isa.yaml|zeronyte_zmmul/zeronyte_zmmul_platform.yaml|rtl/DeepNyte/rv32i/generated/braid64/RiscvSpeculative.sv|runMain scabook.riscv.GenerateDeep braid64|zmmul"
  "knot64|deepnyte|sim/build_issue_sim.sh|knot64_sim|zeronyte_zmmul/zeronyte_zmmul_isa.yaml|zeronyte_zmmul/zeronyte_zmmul_platform.yaml|rtl/DeepNyte/rv32i/generated/knot64/RiscvSpeculative.sv|runMain scabook.riscv.GenerateDeep knot64|zmmul"
  "span64|deepnyte|sim/build_issue_sim.sh|span64_sim|zeronyte_zmmul/zeronyte_zmmul_isa.yaml|zeronyte_zmmul/zeronyte_zmmul_platform.yaml|rtl/DeepNyte/rv32i/generated/span64/RiscvSpeculative.sv|runMain scabook.riscv.GenerateDeep span64|zmmul"
  "turn64|deepnyte|sim/build_issue_sim.sh|turn64_sim|zeronyte_zmmul/zeronyte_zmmul_isa.yaml|zeronyte_zmmul/zeronyte_zmmul_platform.yaml|rtl/DeepNyte/rv32i/generated/turn64/RiscvSpeculative.sv|runMain scabook.riscv.GenerateDeep turn64|zmmul"
  "harp64|deepnyte|sim/build_issue_sim.sh|harp64_sim|zeronyte_zmmul/zeronyte_zmmul_isa.yaml|zeronyte_zmmul/zeronyte_zmmul_platform.yaml|rtl/DeepNyte/rv32i/generated/harp64/RiscvSpeculative.sv|runMain scabook.riscv.GenerateDeep harp64|zmmul"
  "flight64|deepnyte|sim/build_issue_sim.sh|flight64_sim|zeronyte_zmmul/zeronyte_zmmul_isa.yaml|zeronyte_zmmul/zeronyte_zmmul_platform.yaml|rtl/DeepNyte/rv32i/generated/flight64/RiscvSpeculative.sv|runMain scabook.riscv.GenerateDeep flight64|zmmul"
  "silk64|deepnyte|sim/build_issue_sim.sh|silk64_sim|zeronyte_zmmul/zeronyte_zmmul_isa.yaml|zeronyte_zmmul/zeronyte_zmmul_platform.yaml|rtl/DeepNyte/rv32i/generated/silk64/RiscvSpeculative.sv|runMain scabook.riscv.GenerateDeep silk64|zmmul"
  "pool128|deepnyte|sim/build_issue_sim.sh|pool128_sim|zeronyte_zmmul/zeronyte_zmmul_isa.yaml|zeronyte_zmmul/zeronyte_zmmul_platform.yaml|rtl/DeepNyte/rv32i/generated/pool128/RiscvSpeculative.sv|runMain scabook.riscv.GenerateDeep pool128|zmmul"
  "line64|deepnyte|sim/build_issue_sim.sh|line64_sim|zeronyte_zmmul/zeronyte_zmmul_isa.yaml|zeronyte_zmmul/zeronyte_zmmul_platform.yaml|rtl/DeepNyte/rv32i/generated/line64/RiscvSpeculative.sv|runMain scabook.riscv.GenerateDeep line64|zmmul"
  "pool64|deepnyte|sim/build_issue_sim.sh|pool64_sim|zeronyte_zmmul/zeronyte_zmmul_isa.yaml|zeronyte_zmmul/zeronyte_zmmul_platform.yaml|rtl/DeepNyte/rv32i/generated/pool64/RiscvSpeculative.sv|runMain scabook.riscv.GenerateDeep pool64|zmmul"
  "step64|deepnyte|sim/build_issue_sim.sh|step64_sim|zeronyte_zmmul/zeronyte_zmmul_isa.yaml|zeronyte_zmmul/zeronyte_zmmul_platform.yaml|rtl/DeepNyte/rv32i/generated/step64/RiscvSpeculative.sv|runMain scabook.riscv.GenerateDeep step64|zmmul"
  "dash64|deepnyte|sim/build_issue_sim.sh|dash64_sim|zeronyte_zmmul/zeronyte_zmmul_isa.yaml|zeronyte_zmmul/zeronyte_zmmul_platform.yaml|rtl/DeepNyte/rv32i/generated/dash64/RiscvSpeculative.sv|runMain scabook.riscv.GenerateDeep dash64|zmmul"
  "weft64|deepnyte|sim/build_issue_sim.sh|weft64_sim|zeronyte_zmmul/zeronyte_zmmul_isa.yaml|zeronyte_zmmul/zeronyte_zmmul_platform.yaml|rtl/DeepNyte/rv32i/generated/weft64/RiscvSpeculative.sv|runMain scabook.riscv.GenerateDeep weft64|zmmul"
  "ribbon64|deepnyte|sim/build_issue_sim.sh|ribbon64_sim|zeronyte_zmmul/zeronyte_zmmul_isa.yaml|zeronyte_zmmul/zeronyte_zmmul_platform.yaml|rtl/DeepNyte/rv32i/generated/ribbon64/RiscvSpeculative.sv|runMain scabook.riscv.GenerateDeep ribbon64|zmmul"
  "shelter64|deepnyte|sim/build_issue_sim.sh|shelter64_sim|zeronyte_zmmul/zeronyte_zmmul_isa.yaml|zeronyte_zmmul/zeronyte_zmmul_platform.yaml|rtl/DeepNyte/rv32i/generated/shelter64/RiscvSpeculative.sv|runMain scabook.riscv.GenerateDeep shelter64|zmmul"
  "bridge64|deepnyte|sim/build_issue_sim.sh|bridge64_sim|zeronyte_zmmul/zeronyte_zmmul_isa.yaml|zeronyte_zmmul/zeronyte_zmmul_platform.yaml|rtl/DeepNyte/rv32i/generated/bridge64/RiscvSpeculative.sv|runMain scabook.riscv.GenerateDeep bridge64|zmmul"
  "reach64|deepnyte|sim/build_issue_sim.sh|reach64_sim|zeronyte_zmmul/zeronyte_zmmul_isa.yaml|zeronyte_zmmul/zeronyte_zmmul_platform.yaml|rtl/DeepNyte/rv32i/generated/reach64/RiscvSpeculative.sv|runMain scabook.riscv.GenerateDeep reach64|zmmul"
  "chain64|deepnyte|sim/build_issue_sim.sh|chain64_sim|zeronyte_zmmul/zeronyte_zmmul_isa.yaml|zeronyte_zmmul/zeronyte_zmmul_platform.yaml|rtl/DeepNyte/rv32i/generated/chain64/RiscvSpeculative.sv|runMain scabook.riscv.GenerateDeep chain64|zmmul"
  "weave64|deepnyte|sim/build_issue_sim.sh|weave64_sim|zeronyte_zmmul/zeronyte_zmmul_isa.yaml|zeronyte_zmmul/zeronyte_zmmul_platform.yaml|rtl/DeepNyte/rv32i/generated/weave64/RiscvSpeculative.sv|runMain scabook.riscv.GenerateDeep weave64|zmmul"
  "splice64|deepnyte|sim/build_issue_sim.sh|splice64_sim|zeronyte_zmmul/zeronyte_zmmul_isa.yaml|zeronyte_zmmul/zeronyte_zmmul_platform.yaml|rtl/DeepNyte/rv32i/generated/splice64/RiscvSpeculative.sv|runMain scabook.riscv.GenerateDeep splice64|zmmul"
  "rejoin64|deepnyte|sim/build_issue_sim.sh|rejoin64_sim|zeronyte_zmmul/zeronyte_zmmul_isa.yaml|zeronyte_zmmul/zeronyte_zmmul_platform.yaml|rtl/DeepNyte/rv32i/generated/rejoin64/RiscvSpeculative.sv|runMain scabook.riscv.GenerateDeep rejoin64|zmmul"
  "crest64|deepnyte|sim/build_issue_sim.sh|crest64_sim|zeronyte_zmmul/zeronyte_zmmul_isa.yaml|zeronyte_zmmul/zeronyte_zmmul_platform.yaml|rtl/DeepNyte/rv32i/generated/crest64/RiscvSpeculative.sv|runMain scabook.riscv.GenerateDeep crest64|zmmul"
  "glide64|deepnyte|sim/build_issue_sim.sh|glide64_sim|zeronyte_zmmul/zeronyte_zmmul_isa.yaml|zeronyte_zmmul/zeronyte_zmmul_platform.yaml|rtl/DeepNyte/rv32i/generated/glide64/RiscvSpeculative.sv|runMain scabook.riscv.GenerateDeep glide64|zmmul"
  "trim64|deepnyte|sim/build_issue_sim.sh|trim64_sim|zeronyte_zmmul/zeronyte_zmmul_isa.yaml|zeronyte_zmmul/zeronyte_zmmul_platform.yaml|rtl/DeepNyte/rv32i/generated/trim64/RiscvSpeculative.sv|runMain scabook.riscv.GenerateDeep trim64|zmmul"
  "sprint64|deepnyte|sim/build_issue_sim.sh|sprint64_sim|zeronyte_zmmul/zeronyte_zmmul_isa.yaml|zeronyte_zmmul/zeronyte_zmmul_platform.yaml|rtl/DeepNyte/rv32i/generated/sprint64/RiscvSpeculative.sv|runMain scabook.riscv.GenerateDeep sprint64|zmmul"
  "prism64|deepnyte|sim/build_issue_sim.sh|prism64_sim|zeronyte_zmmul/zeronyte_zmmul_isa.yaml|zeronyte_zmmul/zeronyte_zmmul_platform.yaml|rtl/DeepNyte/rv32i/generated/prism64/RiscvSpeculative.sv|runMain scabook.riscv.GenerateDeep prism64|zmmul"
  "jet64|deepnyte|sim/build_issue_sim.sh|jet64_sim|zeronyte_zmmul/zeronyte_zmmul_isa.yaml|zeronyte_zmmul/zeronyte_zmmul_platform.yaml|rtl/DeepNyte/rv32i/generated/jet64/RiscvSpeculative.sv|runMain scabook.riscv.GenerateDeep jet64|zmmul"
  "stride64|deepnyte|sim/build_issue_sim.sh|stride64_sim|zeronyte_zmmul/zeronyte_zmmul_isa.yaml|zeronyte_zmmul/zeronyte_zmmul_platform.yaml|rtl/DeepNyte/rv32i/generated/stride64/RiscvSpeculative.sv|runMain scabook.riscv.GenerateDeep stride64|zmmul"
  "paced|deepnyte|sim/build_issue_sim.sh|paced_sim|zeronyte_zmmul/zeronyte_zmmul_isa.yaml|zeronyte_zmmul/zeronyte_zmmul_platform.yaml|rtl/DeepNyte/rv32i/generated/paced/RiscvSpeculative.sv|runMain scabook.riscv.GenerateDeep paced|zmmul"
  "flow64|deepnyte|sim/build_issue_sim.sh|flow64_sim|zeronyte_zmmul/zeronyte_zmmul_isa.yaml|zeronyte_zmmul/zeronyte_zmmul_platform.yaml|rtl/DeepNyte/rv32i/generated/flow64/RiscvSpeculative.sv|runMain scabook.riscv.GenerateDeep flow64|zmmul"
  "pair64|deepnyte|sim/build_issue_sim.sh|pair64_sim|zeronyte_zmmul/zeronyte_zmmul_isa.yaml|zeronyte_zmmul/zeronyte_zmmul_platform.yaml|rtl/DeepNyte/rv32i/generated/pair64/RiscvSpeculative.sv|runMain scabook.riscv.GenerateDeep pair64|zmmul"
  "muladd|deepnyte|sim/build_issue_sim.sh|muladd_sim|zeronyte_zmmul/zeronyte_zmmul_isa.yaml|zeronyte_zmmul/zeronyte_zmmul_platform.yaml|rtl/DeepNyte/rv32i/generated/muladd/RiscvSpeculative.sv|runMain scabook.riscv.GenerateDeep muladd|zmmul"
  "specunyte|specunyte|sim/build_issue_sim.sh|specu_sim|zeronyte/zeronyte_isa.yaml|zeronyte/zeronyte_platform.yaml|rtl/SpecuNyte/rv32i/generated/RiscvSpeculative.sv|runMain scabook.riscv.GenerateSpecu|i"
  "unified|specunyte|sim/build_issue_sim.sh|unified_sim|zeronyte/zeronyte_isa.yaml|zeronyte/zeronyte_platform.yaml|rtl/SpecuNyte/rv32i/generated/unified/RiscvSpeculative.sv|runMain scabook.riscv.GenerateControl unified|i"
  "early|specunyte|sim/build_issue_sim.sh|early_sim|zeronyte/zeronyte_isa.yaml|zeronyte/zeronyte_platform.yaml|rtl/SpecuNyte/rv32i/generated/early/RiscvSpeculative.sv|runMain scabook.riscv.GenerateControl early|i"
  "combined|specunyte|sim/build_issue_sim.sh|combined_sim|zeronyte/zeronyte_isa.yaml|zeronyte/zeronyte_platform.yaml|rtl/SpecuNyte/rv32i/generated/combined/RiscvSpeculative.sv|runMain scabook.riscv.GenerateControl combined|i"
  "balanced|specunyte|sim/build_issue_sim.sh|balanced_sim|zeronyte/zeronyte_isa.yaml|zeronyte/zeronyte_platform.yaml|rtl/SpecuNyte/rv32i/generated/balanced/RiscvSpeculative.sv|runMain scabook.riscv.GenerateControl balanced|i"
  "pair32|quadreordernyte|sim/build_issue_sim.sh|pair32_sim|zeronyte/zeronyte_isa.yaml|zeronyte/zeronyte_platform.yaml|rtl/QuadReorderNyte/rv32i/generated/pair32/RiscvSpeculative.sv|runMain scabook.riscv.GenerateQuad pair32|i"
  "quad32|quadreordernyte|sim/build_issue_sim.sh|quad32_sim|zeronyte/zeronyte_isa.yaml|zeronyte/zeronyte_platform.yaml|rtl/QuadReorderNyte/rv32i/generated/quad32/RiscvSpeculative.sv|runMain scabook.riscv.GenerateQuad quad32|i"
  "quad64|quadreordernyte|sim/build_issue_sim.sh|quad64_sim|zeronyte/zeronyte_isa.yaml|zeronyte/zeronyte_platform.yaml|rtl/QuadReorderNyte/rv32i/generated/quad64/RiscvSpeculative.sv|runMain scabook.riscv.GenerateQuad quad64|i"
  "reordernyte|reordernyte|sim/build_issue_sim.sh|reorder_sim|zeronyte/zeronyte_isa.yaml|zeronyte/zeronyte_platform.yaml|rtl/ReorderNyte/rv32i/generated/RiscvOutOfOrder.sv|runMain scabook.riscv.GenerateReorder|i"
  "duoissuenyte|duoissuenyte|sim/build_issue_sim.sh|issue2_sim|zeronyte/zeronyte_isa.yaml|zeronyte/zeronyte_platform.yaml|rtl/DuoIssueNyte/rv32i/generated/2/RiscvSuperscalar2Way.sv|runMain scabook.riscv.GenerateIssue 2|i"
  "issue3|duoissuenyte|sim/build_issue_sim.sh|issue3_sim|zeronyte/zeronyte_isa.yaml|zeronyte/zeronyte_platform.yaml|rtl/DuoIssueNyte/rv32i/generated/3/RiscvSuperscalar3Way.sv|runMain scabook.riscv.GenerateIssue 3|i"
  "issue4|duoissuenyte|sim/build_issue_sim.sh|issue4_sim|zeronyte/zeronyte_isa.yaml|zeronyte/zeronyte_platform.yaml|rtl/DuoIssueNyte/rv32i/generated/4/RiscvSuperscalar4Way.sv|runMain scabook.riscv.GenerateIssue 4|i"
  "singleissue|duoissuenyte|sim/build_issue_sim.sh|issue1_sim|zeronyte/zeronyte_isa.yaml|zeronyte/zeronyte_platform.yaml|rtl/DuoIssueNyte/rv32i/generated/1/RiscvSingleIssue.sv|runMain scabook.riscv.GenerateIssue 1|i"
  "cycle|duoissuenyte|sim/build_issue_sim.sh|issuecycle_sim|zeronyte/zeronyte_isa.yaml|zeronyte/zeronyte_platform.yaml|rtl/DuoIssueNyte/rv32i/generated/cycle/RiscvCycle.sv|runMain scabook.riscv.GenerateCycle|i"
  "staged|duoissuenyte|sim/build_issue_sim.sh|issuestaged_sim|zeronyte/zeronyte_isa.yaml|zeronyte/zeronyte_platform.yaml|rtl/DuoIssueNyte/rv32i/generated/staged/RiscvStagedIssue.sv|runMain scabook.riscv.GenerateStaged|i"
  "octonyte|octonyte|sim/build_octonyte_sim.sh|octonyte_sim|octonyte/octonyte_isa.yaml|octonyte/octonyte_platform.yaml|rtl/generators/generated_sim/verilog_hierarchical_timed/OctoNyteRV32ICore.v|generators/runMain generators.GenerateHierarchicalRTL --core-family OctoNyte --core-variant rv32i --cosimulate|i"
  "tetranyte|tetranyte|sim/build_tetranyte_sim.sh|tetranyte_sim|tetranyte/tetranyte_isa.yaml|tetranyte/tetranyte_platform.yaml|rtl/generators/generated_sim/verilog_hierarchical_timed/TetraNyteRV32ICore.v|generators/runMain generators.GenerateHierarchicalRTL --core-family TetraNyte --core-variant rv32i --cosimulate|i"
  "tetranyte-im|tetranyte_im|sim/build_tetranyte_im_sim.sh|tetranyte_im_sim|tetranyte_im/tetranyte_im_isa.yaml|tetranyte_im/tetranyte_im_platform.yaml|rtl/generators/generated_sim/verilog_hierarchical_timed/TetraNyteRV32IMCore.v|generators/runMain generators.GenerateHierarchicalRTL --core-family TetraNyte --core-variant rv32im --cosimulate|im"
  "tetranyte-zmmul|tetranyte_zmmul|sim/build_tetranyte_zmmul_sim.sh|tetranyte_zmmul_sim|tetranyte_zmmul/tetranyte_zmmul_isa.yaml|tetranyte_zmmul/tetranyte_zmmul_platform.yaml|rtl/generators/generated_sim/verilog_hierarchical_timed/TetraNyteRV32IZmmulCore.v|generators/runMain generators.GenerateHierarchicalRTL --core-family TetraNyte --core-variant rv32i_Zmmul --cosimulate|zmmul"
  "octonyte-zmmul|octonyte_zmmul|sim/build_octonyte_zmmul_sim.sh|octonyte_zmmul_sim|octonyte_zmmul/octonyte_zmmul_isa.yaml|octonyte_zmmul/octonyte_zmmul_platform.yaml|rtl/generators/generated_sim/verilog_hierarchical_timed/OctoNyteRV32IZmmulCore.v|generators/runMain generators.GenerateHierarchicalRTL --core-family OctoNyte --core-variant rv32i_Zmmul --cosimulate|zmmul"
  "zeronyte|zeronyte|sim/build_zeronyte_sim.sh|zeronyte_sim|zeronyte/zeronyte_isa.yaml|zeronyte/zeronyte_platform.yaml|rtl/generators/generated_sim/verilog_hierarchical_timed/ZeroNyteRV32ICore.v|generators/runMain generators.GenerateHierarchicalRTL --core-family ZeroNyte --core-variant rv32i --cosimulate|i"
  "zeronyte-cache|zeronyte|sim/build_zeronyte_cache_sim.sh|zeronyte_cache_sim|zeronyte/zeronyte_isa.yaml|zeronyte/zeronyte_platform.yaml|rtl/generators/generated_sim/verilog_hierarchical_timed/ZeroNyteRV32ICoreWithCache.v|generators/runMain generators.GenerateHierarchicalRTL --core-family ZeroNyte --core-variant rv32i --cosimulate|i"
  "zeronyte-im|zeronyte_im|sim/build_zeronyte_im_sim.sh|zeronyte_im_sim|zeronyte_im/zeronyte_im_isa.yaml|zeronyte_im/zeronyte_im_platform.yaml|rtl/generators/generated_sim/verilog_hierarchical_timed/ZeroNyteRV32IMCore.v|generators/runMain generators.GenerateHierarchicalRTL --core-family ZeroNyte --core-variant rv32im --cosimulate|im"
  "zeronyte-zmmul|zeronyte_zmmul|sim/build_zeronyte_zmmul_sim.sh|zeronyte_zmmul_sim|zeronyte_zmmul/zeronyte_zmmul_isa.yaml|zeronyte_zmmul/zeronyte_zmmul_platform.yaml|rtl/generators/generated_sim/verilog_hierarchical_timed/ZeroNyteRV32IZmmulCore.v|generators/runMain generators.GenerateHierarchicalRTL --core-family ZeroNyte --core-variant rv32i_Zmmul --cosimulate|zmmul"
  "zeronyte-zmmul-cache|zeronyte_zmmul|sim/build_zeronyte_zmmul_cache_sim.sh|zeronyte_zmmul_cache_sim|zeronyte_zmmul/zeronyte_zmmul_isa.yaml|zeronyte_zmmul/zeronyte_zmmul_platform.yaml|rtl/generators/generated_sim/verilog_hierarchical_timed/ZeroNyteRV32IZmmulCoreWithCache.v|generators/runMain generators.GenerateHierarchicalRTL --core-family ZeroNyte --core-variant rv32i_Zmmul_cache --cosimulate|zmmul"
)

print_usage() {
  echo "Usage: $(basename "$0") --processor <name> [--smoke-test] [--timeout <seconds>]"
  echo ""
  echo "Available Processors and Feature Sets:"
  for config in "${AVAILABLE_PROCESSORS[@]}"; do
    IFS="|" read -r proc_name _ _ _ _ _ _ _ feat <<< "$config"
    display_feat="$feat"
    if [[ "$feat" == "zmmul" || "$feat" == "im" ]]; then
      display_feat="i, $feat"
    fi
    echo "  $proc_name (Features: $display_feat)"
  done
  echo ""
  echo "RV32i processors only do the base tests."
  echo "Zmmul adds just multiplier tests."
  echo "RV32IM executes integer, multiplier, and divider tests."
  echo ""
}

PROCESSOR=""
SMOKE_TEST=false
TIMEOUT_SECS=3600
TIMEOUT_SPECIFIED=false
RUN_ALL=false

if [[ $# -eq 0 ]]; then
  print_usage
  exit 0
fi

while [[ $# -gt 0 ]]; do
  case "$1" in
    --processor|-p)
      if [[ $# -lt 2 ]]; then
        echo "Error: --processor requires an argument" >&2
        exit 1
      fi
      PROCESSOR="$2"
      shift 2
      ;;
    --help|-h)
      print_usage
      exit 0
      ;;
    --smoke-test)
      SMOKE_TEST=true
      shift
      ;;
    --timeout)
      if [[ $# -lt 2 ]]; then
        echo "Error: --timeout requires a value in seconds" >&2
        exit 1
      fi
      TIMEOUT_SECS="$2"
      TIMEOUT_SPECIFIED=true
      shift 2
      ;;
    --all)
      RUN_ALL=true
      shift
      ;;
    *)
      echo "Unknown argument: $1" >&2
      print_usage >&2
      exit 1
      ;;
  esac
done

if [[ "$RUN_ALL" == "true" ]]; then
  echo "================================================="
  echo "Executing Nightly Conformance Suite for ALL targets"
  echo "================================================="
  
  LOG_DIR="$SCRIPT_DIR/output/nightly_logs"
  mkdir -p "$LOG_DIR"
  declare -a SUMMARY=()
  
  for config in "${AVAILABLE_PROCESSORS[@]}"; do
    IFS="|" read -r proc_name _ <<< "$config"
    echo ""
    echo "Starting: $proc_name ..."
    LOG_FILE="$LOG_DIR/${proc_name}.log"
    
    # Run the script recursively
    set +e
    "$0" --processor "$proc_name" > "$LOG_FILE" 2>&1
    set -e
    
    PASSES=$(grep -c " : Passed" "$LOG_FILE" || true)
    FAILS=$(grep -c " : Failed" "$LOG_FILE" || true)
    
    if [[ $PASSES -eq 0 && $FAILS -eq 0 ]]; then
      SUMMARY+=("❌ $proc_name: BUILD/SIM FAILED (Check nightly_logs/${proc_name}.log)")
    elif [[ $FAILS -gt 0 ]]; then
      SUMMARY+=("❌ $proc_name: $PASSES Passed, $FAILS Failed")
    else
      SUMMARY+=("✅ $proc_name: $PASSES Passed, $FAILS Failed")
    fi
  done
  
  echo ""
  echo "================================================="
  echo "       Nightly Conformance Final Summary         "
  echo "================================================="
  for s in "${SUMMARY[@]}"; do
    echo "$s"
  done
  echo "================================================="
  exit 0
fi

if [[ -z "$PROCESSOR" ]]; then
  echo "Error: You must specify a --processor." >&2
  print_usage
  exit 1
fi

FOUND=0
for config in "${AVAILABLE_PROCESSORS[@]}"; do
  IFS="|" read -r proc_name dut_name sim_build sim_bin isa_yaml platform_yaml rtl_top rtl_task feat <<< "$config"
  if [[ "$PROCESSOR" == "$proc_name" ]]; then
    DUT_NAME="$dut_name"
    SIM_BUILD_SCRIPT="$SCRIPT_DIR/$sim_build"
    SIM_BINARY="$sim_bin"
    ISA_FILE="$isa_yaml"
    PLATFORM_FILE="$platform_yaml"
    RTL_TOP="$REPO_ROOT/$rtl_top"
    RTL_GEN_TASK="$rtl_task"
    FEATURE_SET="$feat"
    FOUND=1
    break
  fi
done

if [[ $FOUND -eq 0 ]]; then
  echo "Unsupported processor: $PROCESSOR" >&2
  echo ""
  print_usage
  exit 1
fi

if [[ "$PROCESSOR" == "octonyte" && "$TIMEOUT_SPECIFIED" == "false" ]]; then
  TIMEOUT_SECS=120
fi

# Prefer local virtualenv bins early so riscof check succeeds
VENV_BIN="$REPO_ROOT/.venv/bin"
if [[ -d "$VENV_BIN" ]]; then
  export PATH="$VENV_BIN:$PATH"
else
  echo "Warning: expected virtual environment bin directory at $VENV_BIN" >&2
fi

# Toolchain prefix (riscv32 toolchains often installed as riscv64-unknown-elf-)
export RISCV_PREFIX="${RISCV_TOOLCHAIN_PREFIX:-riscv64-unknown-elf-}"
TOOLCHAIN_ROOT="${RISCV_TOOLCHAIN_ROOT:-$REPO_ROOT/.venv/tools/riscv}"
if [[ -d "$TOOLCHAIN_ROOT/bin" ]]; then
  export PATH="$TOOLCHAIN_ROOT/bin:$PATH"
fi

# Provide riscv32 aliases to the riscv64 toolchain if needed
ALIAS_BIN="$SCRIPT_DIR/toolchain_alias/bin"
mkdir -p "$ALIAS_BIN"
TOOLS=(gcc g++ as ld objcopy objdump ar ranlib readelf)
for t in "${TOOLS[@]}"; do
  if [[ -x "$TOOLCHAIN_ROOT/bin/riscv64-unknown-elf-$t" ]]; then
    ln -sf "$TOOLCHAIN_ROOT/bin/riscv64-unknown-elf-$t" "$ALIAS_BIN/riscv32-unknown-elf-$t" || true
  elif command -v "riscv64-unknown-elf-$t" >/dev/null 2>&1; then
    ln -sf "$(command -v "riscv64-unknown-elf-$t")" "$ALIAS_BIN/riscv32-unknown-elf-$t" || true
  fi
done
export PATH="$ALIAS_BIN:$PATH"

SPIKE_BIN_DIR=""
if command -v spike >/dev/null 2>&1; then
  SPIKE_BIN_DIR=$(dirname "$(command -v spike)")
elif [[ -x "$REPO_ROOT/.venv/tools/riscv/bin/spike" ]]; then
  SPIKE_BIN_DIR="$REPO_ROOT/.venv/tools/riscv/bin"
fi

if [[ ! -d "$RISCV_ARCH_TEST_ROOT" ]]; then
  echo "RISCV_ARCH_TEST_ROOT not found at $RISCV_ARCH_TEST_ROOT" >&2
  exit 1
fi

if [[ -d "$RISCV_ARCH_TEST_ROOT/riscv-test-suite/env" ]]; then
  ARCH_TEST_LAYOUT="legacy"
  BASE_SUITE_I="$RISCV_ARCH_TEST_ROOT/riscv-test-suite/rv32i_m/I"
  BASE_SUITE_M="$RISCV_ARCH_TEST_ROOT/riscv-test-suite/rv32i_m/M"
  ENV_ROOT="$RISCV_ARCH_TEST_ROOT/riscv-test-suite/env"
elif [[ -d "$RISCV_ARCH_TEST_ROOT/tests/env" ]]; then
  ARCH_TEST_LAYOUT="current"
  BASE_SUITE_I="$RISCV_ARCH_TEST_ROOT/tests/rv32i/I"
  BASE_SUITE_M="$RISCV_ARCH_TEST_ROOT/tests/rv32i/M"
  ENV_ROOT="$RISCV_ARCH_TEST_ROOT/tests/env"
else
  echo "Could not detect RISC-V architecture test layout under $RISCV_ARCH_TEST_ROOT" >&2
  echo "Expected either riscv-test-suite/env or tests/env." >&2
  exit 1
fi

if [[ ! -d "$BASE_SUITE_I" ]]; then
  echo "RV32I test suite not found at $BASE_SUITE_I" >&2
  exit 1
fi

if [[ -n "$RISCV_PLUGIN_ROOT" ]]; then
  PLUGIN_ROOT="$RISCV_PLUGIN_ROOT"
else
  for candidate in \
    "$REPO_ROOT/.venv/tools/riscv-conformance/riscof-plugins" \
    "$RISCV_ARCH_TEST_ROOT/riscof-plugins/rv32" \
    "$RISCV_ARCH_TEST_ROOT/riscof-plugins"; do
    if [[ -f "$candidate/spike_simple/riscof_spike_simple.py" ]]; then
      PLUGIN_ROOT="$candidate"
      break
    fi
  done
fi

if [[ ! -f "$PLUGIN_ROOT/spike_simple/riscof_spike_simple.py" ]]; then
  echo "RISCOF spike_simple plugin not found." >&2
  echo "Expected it under RISCV_PLUGIN_ROOT/spike_simple or $REPO_ROOT/.venv/tools/riscv-conformance/riscof-plugins/spike_simple." >&2
  echo "Run .devcontainer/install_riscv_conformance_tests.sh to install the standalone RISCOF plugins." >&2
  exit 1
fi

if [[ -z "$SPIKE_BIN_DIR" ]]; then
  echo "Spike executable not found in PATH or $REPO_ROOT/.venv/tools/riscv/bin." >&2
  echo "Run .devcontainer/install_riscv_conformance_tests.sh to build Spike." >&2
  exit 1
fi

RISCOF_CMD=()
if [[ -x "$VENV_BIN/python3" ]] && "$VENV_BIN/python3" -c "import riscof.cli" >/dev/null 2>&1; then
  RISCOF_CMD=("$VENV_BIN/python3" -m riscof.cli)
elif command -v riscof >/dev/null 2>&1; then
  # The console script omits the working directory needed by sibling DUT adapters.
  export PYTHONPATH="$SCRIPT_DIR/riscof${PYTHONPATH:+:$PYTHONPATH}"
  RISCOF_CMD=(riscof)
else
  echo "riscof CLI not found. Run 'uv sync' from the repository root, then retry." >&2
  exit 1
fi

if [[ ! -x "$SIM_BUILD_SCRIPT" ]]; then
  echo "Simulation build script not found for $PROCESSOR: $SIM_BUILD_SCRIPT" >&2
  exit 1
fi

# Always clean stale RTL and simulation caches to ensure fresh builds
echo "Cleaning stale simulation caches and forcing RTL generation via sbt $RTL_GEN_TASK ..."
rm -f "$RTL_TOP"
RTL_PROJECT="$REPO_ROOT/rtl"
ISSUE_MODEL=""
if [[ "$DUT_NAME" == "deepnyte" ]]; then
  ISSUE_MODEL=DeepNyte
  RTL_PROJECT="$RTL_PROJECT/DeepNyte/rv32i"
  export ISSUE_WIDTH=deep
  if [[ "$PROCESSOR" == retimed || "$PROCESSOR" == credit || "$PROCESSOR" == names72 || "$PROCESSOR" == names76 || "$PROCESSOR" == drain || "$PROCESSOR" == stream || "$PROCESSOR" == sustained || "$PROCESSOR" == btb || "$PROCESSOR" == btbif || "$PROCESSOR" == ras || "$PROCESSOR" == stack || "$PROCESSOR" == ahead || "$PROCESSOR" == relay || "$PROCESSOR" == tag || "$PROCESSOR" == fusion || "$PROCESSOR" == fusion2 || "$PROCESSOR" == indexed || "$PROCESSOR" == tandem || "$PROCESSOR" == tagwatch || "$PROCESSOR" == scout || "$PROCESSOR" == coupled || "$PROCESSOR" == checkpoint || "$PROCESSOR" == prefix || "$PROCESSOR" == d7mul || "$PROCESSOR" == mul4 || "$PROCESSOR" == mulflow || "$PROCESSOR" == rapid || "$PROCESSOR" == swift || "$PROCESSOR" == pstack || "$PROCESSOR" == pahead || "$PROCESSOR" == ptag || "$PROCESSOR" == plink || "$PROCESSOR" == pqueue || "$PROCESSOR" == ptwin || "$PROCESSOR" == pslice || "$PROCESSOR" == pburst || "$PROCESSOR" == pfinish || "$PROCESSOR" == carry64 || "$PROCESSOR" == launch64 || "$PROCESSOR" == pulse64 || "$PROCESSOR" == surge64 || "$PROCESSOR" == spark64 || "$PROCESSOR" == ribbon64 || "$PROCESSOR" == weft64 || "$PROCESSOR" == dash64 || "$PROCESSOR" == step64 || "$PROCESSOR" == pool64 || "$PROCESSOR" == line64 || "$PROCESSOR" == pool128 || "$PROCESSOR" == silk64 || "$PROCESSOR" == flight64 || "$PROCESSOR" == harp64 || "$PROCESSOR" == turn64 || "$PROCESSOR" == arc64 || "$PROCESSOR" == bay64 || "$PROCESSOR" == cove64 || "$PROCESSOR" == quay64 || "$PROCESSOR" == braid64 || "$PROCESSOR" == knot64 || "$PROCESSOR" == span64 || "$PROCESSOR" == pivot64 || "$PROCESSOR" == shelter64 || "$PROCESSOR" == bridge64 || "$PROCESSOR" == reach64 || "$PROCESSOR" == chain64 || "$PROCESSOR" == weave64 || "$PROCESSOR" == splice64 || "$PROCESSOR" == rejoin64 || "$PROCESSOR" == crest64 || "$PROCESSOR" == glide64 || "$PROCESSOR" == trim64 || "$PROCESSOR" == sprint64 || "$PROCESSOR" == prism64 || "$PROCESSOR" == jet64 || "$PROCESSOR" == stride64 || "$PROCESSOR" == paced || "$PROCESSOR" == muladd || "$PROCESSOR" == flow64 || "$PROCESSOR" == pair64 ]]; then ISSUE_WIDTH="$PROCESSOR"; fi
  rm -rf "$SCRIPT_DIR/sim/build/${ISSUE_WIDTH}_obj"
elif [[ "$DUT_NAME" == "specunyte" ]]; then
  ISSUE_MODEL=SpecuNyte
  RTL_PROJECT="$RTL_PROJECT/SpecuNyte/rv32i"
  export ISSUE_WIDTH="$PROCESSOR"
  if [[ "$PROCESSOR" == specunyte ]]; then ISSUE_WIDTH=specu; fi
  rm -rf "$SCRIPT_DIR/sim/build/${ISSUE_WIDTH}_obj"
elif [[ "$DUT_NAME" == "quadreordernyte" ]]; then
  ISSUE_MODEL=QuadReorderNyte
  RTL_PROJECT="$RTL_PROJECT/QuadReorderNyte/rv32i"
  export ISSUE_WIDTH="$PROCESSOR"
  rm -rf "$SCRIPT_DIR/sim/build/${PROCESSOR}_obj"
elif [[ "$DUT_NAME" == "reordernyte" ]]; then
  ISSUE_MODEL=ReorderNyte
  RTL_PROJECT="$RTL_PROJECT/ReorderNyte/rv32i"
  export ISSUE_WIDTH=ooo
  rm -rf "$SCRIPT_DIR/sim/build/reorder_obj"
elif [[ "$DUT_NAME" == "duoissuenyte" ]]; then
  ISSUE_MODEL=DuoIssueNyte
  RTL_PROJECT="$RTL_PROJECT/DuoIssueNyte/rv32i"
  export ISSUE_WIDTH="${RTL_GEN_TASK##* }"
  if [[ "$PROCESSOR" == staged || "$PROCESSOR" == cycle ]]; then ISSUE_WIDTH="$PROCESSOR"; fi
  rm -rf "$SCRIPT_DIR/sim/build/issue${ISSUE_WIDTH}_obj"
else
  rm -rf "$SCRIPT_DIR/sim/build/${DUT_NAME}_obj"
fi
pushd "$RTL_PROJECT" >/dev/null
sbt "$RTL_GEN_TASK"
popd >/dev/null

if [[ ! -f "$RTL_TOP" ]]; then
  echo "Failed to generate RTL for $PROCESSOR at $RTL_TOP" >&2
  exit 1
fi

# Dynamic suite builder based on feature set
DYN_SUITE="$SCRIPT_DIR/output/dyn_suite_$PROCESSOR"
rm -rf "$DYN_SUITE"
if [[ -n "$ISSUE_MODEL" || "$FEATURE_SET" == zmmul ]]; then
  # Require every base source. The legacy tree has two more plain RV32I
  # tests outside I. Keep their paths distinct, including the second fence.
  if [[ "$ARCH_TEST_LAYOUT" == "legacy" ]]; then
    mkdir -p "$DYN_SUITE/I/src"
    cp "$BASE_SUITE_I/src/"*.S "$DYN_SUITE/I/src/"
    if [[ "$FEATURE_SET" == zmmul ]]; then
      # Legacy RISCOF classifies these four files as M. The ELF reference
      # still runs under RV32I_Zmmul, so DIV and REM cannot pass here.
      mkdir -p "$DYN_SUITE/M/src"
      cp "$BASE_SUITE_M/src/"{mul,mulh,mulhsu,mulhu}-01.S "$DYN_SUITE/M/src/"
    fi
    for test in hints/src/fence-01.S privilege/src/misalign1-jalr-01.S; do
      if [[ -f "$BASE_SUITE_I/../$test" ]]; then
        mkdir -p "$DYN_SUITE/${test%/*}"
        cp "$BASE_SUITE_I/../$test" "$DYN_SUITE/$test"
      fi
    done
  else
    mkdir -p "$DYN_SUITE/I"
    cp "$BASE_SUITE_I/"*.S "$DYN_SUITE/I/"
    if [[ "$FEATURE_SET" == zmmul ]]; then
      mkdir -p "$DYN_SUITE/M"
      cp "$BASE_SUITE_M/"*mul*.S "$DYN_SUITE/M/"
    fi
  fi
elif [[ "$ARCH_TEST_LAYOUT" == "legacy" ]]; then
  mkdir -p "$DYN_SUITE/I/src"
  mkdir -p "$DYN_SUITE/I/references"

  cp "$BASE_SUITE_I/src/"*.S "$DYN_SUITE/I/src/" 2>/dev/null || true
  cp "$BASE_SUITE_I/references/"* "$DYN_SUITE/I/references/" 2>/dev/null || true

  if [[ "$FEATURE_SET" == "im" ]]; then
    cp "$BASE_SUITE_M/src/"*.S "$DYN_SUITE/I/src/" 2>/dev/null || true
    cp "$BASE_SUITE_M/references/"* "$DYN_SUITE/I/references/" 2>/dev/null || true
  fi
else
  mkdir -p "$DYN_SUITE/I"

  cp "$BASE_SUITE_I/"*.S "$DYN_SUITE/I/" 2>/dev/null || true

  if [[ "$FEATURE_SET" == "im" ]]; then
    cp "$BASE_SUITE_M/"*.S "$DYN_SUITE/I/" 2>/dev/null || true
  fi
fi

SUITE_ROOT="$DYN_SUITE"

"$SIM_BUILD_SCRIPT"

PLUGIN_DIR="$SCRIPT_DIR/riscof/$DUT_NAME"
if [[ ! -d "$PLUGIN_DIR" ]]; then
  echo "RISCOF plugin directory not found for $PROCESSOR: $PLUGIN_DIR" >&2
  exit 1
fi

OUTPUT_DIR="$SCRIPT_DIR/output/conformance/$PROCESSOR"
mkdir -p "$OUTPUT_DIR"

REPORT_OPTIONS=()
REFERENCE=spike_simple
REF_PATH="$PLUGIN_ROOT/spike_simple"
if [[ -n "$ISSUE_MODEL" || "$FEATURE_SET" == zmmul ]]; then
  REFERENCE=spike_elf
  REPORT_OPTIONS+=(--no-browser)
  REF_PATH="$SCRIPT_DIR/riscof/spike_elf"
fi
SPIKE_ELF_ISA=rv32i
if [[ "$FEATURE_SET" == zmmul ]]; then SPIKE_ELF_ISA=rv32i_zmmul; fi
CONFIG_GENERATED="$SCRIPT_DIR/riscof/.config.${PROCESSOR}.ini"
cat >"$CONFIG_GENERATED" <<EOF
[RISCOF]
ReferencePlugin=$REFERENCE
ReferencePluginPath=$REF_PATH
DUTPlugin=$DUT_NAME
DUTPluginPath=$DUT_NAME

[$DUT_NAME]
pluginpath=$DUT_NAME
ispec=$ISA_FILE
pspec=$PLATFORM_FILE
PATH=../sim/build
sim=$SIM_BINARY
jobs=1

[$REFERENCE]
pluginpath=$REF_PATH
ispec=$PLUGIN_ROOT/spike_simple/spike_simple_isa.yaml
pspec=$PLUGIN_ROOT/spike_simple/spike_simple_platform.yaml
PATH=$SPIKE_BIN_DIR
elf_isa=$SPIKE_ELF_ISA
EOF

# Workaround for Spike signature dumps failing on multi-threaded concurrent simulators
# Because spike outputs into a single flat directory namespace, SMOKE TEST checks are isolated
if $SMOKE_TEST; then
  # In smoke test we just run the first ADD test manually via the bash script bypassing riscof suite runner
  echo ""
  echo "=============================="
  echo "[SMOKE] Starting add-01.S for $PROCESSOR"
  
  SMOKE_WORK_DIR="$OUTPUT_DIR/add-01"
  mkdir -p "$SMOKE_WORK_DIR"
  
  SMOKE_SUITE_DIR="$SCRIPT_DIR/output/smoke_suite_$PROCESSOR/add-01_suite"
  rm -rf "$SMOKE_SUITE_DIR"
  
  if [[ "$ARCH_TEST_LAYOUT" == "legacy" ]]; then
    mkdir -p "$SMOKE_SUITE_DIR/src"
    mkdir -p "$SMOKE_SUITE_DIR/references"
    cp "$BASE_SUITE_I/src/add-01.S" "$SMOKE_SUITE_DIR/src/"
    cp "$BASE_SUITE_I/references/add-01.reference_output" "$SMOKE_SUITE_DIR/references/" 2>/dev/null || true
  else
    mkdir -p "$SMOKE_SUITE_DIR/I"
    cp "$BASE_SUITE_I/I-add-00.S" "$SMOKE_SUITE_DIR/I/"
  fi
  
  pushd "$SCRIPT_DIR/riscof" >/dev/null
  "${RISCOF_CMD[@]}" run "${REPORT_OPTIONS[@]}" --config "$CONFIG_GENERATED" --suite "$SMOKE_SUITE_DIR" --env "$ENV_ROOT" --work-dir "$SMOKE_WORK_DIR"
  popd >/dev/null

  if [[ -n "$ISSUE_MODEL" ]]; then
    python3 "$SCRIPT_DIR/riscof/verify_issue.py" "$SMOKE_SUITE_DIR" "$SMOKE_WORK_DIR" "$ISSUE_MODEL"
  fi

  # Evaluate Multi-threading coherence identically for all targets
  COPIED=("add-01")
  
  if [[ "$PROCESSOR" == "tetranyte" || "$PROCESSOR" == "octonyte" ]]; then
    for test_name in "${COPIED[@]}"; do
      ELF_PATH=$(find "$SMOKE_WORK_DIR" -path "*${test_name}/dut/*.elf" | head -n1 || true)
      REF_SIG=$(find "$SMOKE_WORK_DIR" -path "*${test_name}/ref/Reference-spike.signature" | head -n1 || true)
      
      if [[ -z "$ELF_PATH" || ! -f "$ELF_PATH" ]]; then
        echo "Could not locate ELF for $test_name under $SMOKE_WORK_DIR" >&2
        continue
      fi
      
      echo "Running per-thread smoke comparisons using $ELF_PATH"
      declare -a THREAD_SIGS=()
      
      NUM_THREADS=4
      if [[ "$PROCESSOR" == "octonyte" ]]; then
        NUM_THREADS=8
      fi
      
      for ((tid=0; tid<NUM_THREADS; tid++)); do
        SIG_PATH="$SMOKE_WORK_DIR/${test_name}/dut/DUT-${DUT_NAME}.thread${tid}.signature"
        LOG_PATH="$SMOKE_WORK_DIR/${test_name}/dut/DUT-${DUT_NAME}.thread${tid}.log"
        THREAD_MASK=$((1 << tid))
        
        VL_TOP="VTetraNyteRV32ICore"
        OBJ_DIR="tetranyte_obj"
        if [[ "$PROCESSOR" == "octonyte" ]]; then
          VL_TOP="VOctoNyteRV32ICore"
          OBJ_DIR="octonyte_obj"
        fi
        
        "$SCRIPT_DIR/sim/build/${OBJ_DIR}/${VL_TOP}" \
          --elf "$ELF_PATH" \
          --signature "$SIG_PATH" \
          --log "$LOG_PATH" \
          --max-cycles 200000 \
          --thread-mask "$THREAD_MASK" \
          --trace-stage || { echo "Thread $tid simulation failed for $test_name" >&2; exit 1; }
          
        echo "[INFO] Thread $tid simulation done for $test_name. Signature: $SIG_PATH"
        THREAD_SIGS+=("$SIG_PATH")
      done
      
      BASE_SIG="${THREAD_SIGS[0]}"
      for sig in "${THREAD_SIGS[@]:1}"; do
        if ! cmp -s "$BASE_SIG" "$sig"; then
          echo "Thread signature mismatch for $test_name: $BASE_SIG vs $sig" >&2
          exit 1
        fi
      done
      echo "[INFO] All thread signatures match each other for $test_name."
      if [[ -n "$REF_SIG" && -f "$REF_SIG" ]]; then
        if cmp -s "$BASE_SIG" "$REF_SIG"; then
          echo "[INFO] Thread signatures match spike reference for $test_name."
        else
          echo "[FAIL] Thread signatures do not match spike reference for $test_name."
          exit 1
        fi
      fi
    done
  fi
  
  echo "[SMOKE] add-01.S PASSED (artifacts under $SMOKE_WORK_DIR)"
  exit 0
fi

# Standard full run
pushd "$SCRIPT_DIR/riscof" >/dev/null
"${RISCOF_CMD[@]}" run "${REPORT_OPTIONS[@]}" --config "$CONFIG_GENERATED" --suite "$SUITE_ROOT" --env "$ENV_ROOT" --work-dir "$OUTPUT_DIR"
popd >/dev/null

if [[ -n "$ISSUE_MODEL" ]]; then
  python3 "$SCRIPT_DIR/riscof/verify_issue.py" "$SUITE_ROOT" "$OUTPUT_DIR" "$ISSUE_MODEL"
fi
echo "RISCV RV32 conformance results for $PROCESSOR available under $OUTPUT_DIR"
