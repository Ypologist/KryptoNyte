#!/usr/bin/env bash
# Apply the same observer to the 80-name Verilator model in a scratch directory.
set -euo pipefail
: "${ILP:?set ILP to the textbook Latex/chapter19/ilp directory}" "${W:?set W to a fresh scratch directory}"
SIM=$(cd "$(dirname "$0")/.." && pwd)
(cd "$ILP" && echo 'a91bc3ec2245d80027e2274f1e37be2ad52cc2b62527354af9b676f699353da4  probe.hpp' | sha256sum -c -)
# Verilator stores an 80-bit scoreboard in three 32-bit words. The push
# signal now also exists in the assertion layer. Observe the same wire.
mkdir -p "$W/probe" "$W/bin"
mode=${1:-sustained}
flags=()
case "$mode" in
  sustained) ;;
  ahead) flags=(-DD7_BTB -DD7_RAS -DD7_STACK_ONLY -DD7_AHEAD) ;;
  *) echo "Expected sustained or ahead" >&2; exit 1 ;;
esac
obj="$SIM/build/${mode}_obj"
sed -e 's/ld\[64\]/ld[80]/' -e 's/R(push)/R(push_layerCapture)/g' \
    -e 's/R(busy) >> e\.a/R(busy)[e.a \/ 32] >> (e.a % 32)/g' \
    -e 's/R(busy) >> e\.b/R(busy)[e.b \/ 32] >> (e.b % 32)/g' \
    -e '/  U issue\[5\]/i\  U promises = 0, exchanges = 0;' \
    -e '/    if (R(push_layerCapture))/i\    if (R(promised)) { CHECK(R(pop) \&\& n \&\& !flush); promises++; }\n    if (R(push_layerCapture) \&\& R(count) == 8) { CHECK(R(promised) \&\& R(tail) == head); exchanges++; }' \
    -e '/    OUT(redirect);/a\    OUT(promises); OUT(exchanges);' \
    "$ILP/probe.hpp" > "$W/probe/probe.hpp"
sed -e '/^int main/i#include "probe.hpp"' -e '/^    retired += n;/i\    obs.sample(cpu,cycle,n,slots);' -e '/^      cpu.final();/i\      obs.finish();' "$SIM/issue_sim.cpp" > "$W/probe/probe.cpp"
if [[ $mode == ahead ]]; then
  cat "$SIM/issue_study/branch_probe.hpp" >>"$W/probe/probe.hpp"
  sed -i -e '/    obs.sample/i\    branchesObserved.sample(cpu);' \
    -e '/      obs.finish/a\      branchesObserved.finish();' "$W/probe/probe.cpp"
fi
grep -q 'obs.sample' "$W/probe/probe.cpp"
grep -q 'obs.finish' "$W/probe/probe.cpp"
grep -q 'R(promised)' "$W/probe/probe.hpp"
grep -Fq 'ld[80]' "$W/probe/probe.hpp"
c++ -O3 -std=c++17 "${flags[@]}" -DISSUE_WIDTH=4 -DSPECULATIVE -DREGISTERED_RECOVERY -I"$SIM" -I"$obj" -I/usr/share/verilator/include -I/usr/share/verilator/include/vltstd "$W/probe/probe.cpp" "$obj"/{elf_loader.o,memory.o,verilated.o,verilated_threads.o,VScalar__ALL.a} -pthread -latomic -o "$W/bin/probe"
