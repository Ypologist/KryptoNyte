# D7 indexed loads from adjacent RV32I instructions

Compare `GenerateDeep drain` (D7 from `cf96c53`) and `GenerateDeep indexed`
on the same four-wide, 12-stage core with a 32-entry ROB, 64 physical
registers, the same predictor and one ordered external port. This experiment
builds on `b4cf8f09`. Call fusion is off in both cases. D7, F1 and F2
regenerated with unchanged mapped inputs. No instruction or port was added.

## Which pair is worth trying?

`tests/sim/issue_study/data_pairs.cpp` (`d351157`, tested in `b23b2f5`)
walks consecutive seven-word D7 retirement records within each image.
Require consecutive PCs, nonzero destinations and the actual producer
dependency. Count a site once per executed producer PC per image. Unvisited
code is outside this census. Rows overlap.

| Sequence | Sites | Dynamic pairs | Same destination |
|---|---:|---:|---:|
| ADD then integer load | 229 | 1,203,715 | 511,903 |
| Above, displacement zero | 166 | 1,039,023 | 479,909 |
| SLLI then SRLI or SRAI | 165 | 647,759 | 431,585 |
| Above, equal nonzero amounts | 138 | 639,504 | 430,469 |
| SLLI by 1 to 3 then ADD | 107 | 507,777 | 400,957 |
| LUI then ADDI | 291 | 425,658 | 411,076 |
| AUIPC then ADDI | 8 | 23,249 | 23,249 |

The second row covers 86% of the first and can reuse the entire computed
address without a second adder. It tests precise retirement even when the
load overwrites its base. Requiring the same destination would exclude
559,114 occurrences. An ADD must have two nonzero source registers.
Scaled ADD allows either source position for the shifted value and
requires a distinct nonzero other input.

## What changed

See [shared Chisel](../../rtl/SpecuNyte/rv32i/src/main/scala/scabook/riscv/RiscvSpeculative.scala)
and [generator](../../rtl/DeepNyte/rv32i/src/main/scala/scabook/riscv/GenerateDeep.scala)
at `dfd2a8d79f24a87c6c370adaad6475cff86de53c`. `Window.indexed` defaults
off and excludes `fusion`. No extra pipeline stage.

| Boundary | D7 | Indexed |
|---|---|---|
| Reservation to rename | Two words | `IndexedPair.encoding` recognizes ADD and LB/LBU/LH/LHU/LW at displacement zero in one live packet. `indexedPairs` follows both advance enables. |
| Dispatch | Two pending grants | Keep both original ROB and rename entries. Record the load in `indexedSlots`. Suppress just its pending bit. |
| Issue to writeback | ADD wakes dependent load for a later grant | ADD still executes and writes its own physical name. Load descriptor complete means its metadata is ready. Its destination remains busy. |
| Head read to retirement | Consume separate completions | `indexedHead` and `plan` use the retained preceding ADD sum. A terminal load waits for its turn on the ordered port. Only an accepted load wakes consumers. |

Each of eight rows has three 77-bit descriptors (valid, PC, instruction,
new and old tags), overwritten on each push including nonmatches. The
ADD slot remains readable until row removal, even after the ADD retires.
A redirect kills the younger live mask. A fault on either fetch prevents
matching. Entry at the second word executes an ordinary load. The folded
path waits for earlier stores and forgoes speculative forwarding. Ordinary
load forwarding is unchanged. No second memory request, replay or
privileged trap machinery is needed. The fault interface halts and
reports PC, cause and value. No asynchronous interrupts are modeled.

[IndexedPrecisionSpec](../../rtl/DeepNyte/rv32i/src/test/scala/scabook/riscv/IndexedPrecisionSpec.scala)
at `de12718` drives delayed responses. At cycle 21 the older store to 8
commits 77. At 23 ADD writes 8 to x4. At 27 LW x4,0(x4) writes 77,
then the consumer retires at 35 and the younger store at 43. On a load
bus error the last write to x4 is the ADD. The core halts at 28 with
PC 0x80000014, cause 5 and address 8. For sum 10 strict alignment halts
at 24 with cause 4 without a load request. A failing older store halts
at 22 with cause 7 before either member. Also tested byte-window mode,
distinct destination, instruction access faults, reset and redirect.

## Count work at the right boundary

`82dd4e7` instruments `indexedRetired` internally on successful acceptance
only. A D7 pair consumes two issue grants and the indexed case consumes
one. Count retired groups as ISA retirements minus committed folds.
`issued` includes wrong-path grants. `fetchEdges` counts enabled fetch
cycles. Neither counter is a count of retired groups.

| All 22, identical inputs | D7 | Indexed |
|---|---:|---:|
| Original ISA instructions | 236,802,283 | 236,802,283 |
| Retired groups | 236,802,283 | 236,065,808 |
| Fetch edges | 346,423,979 | 346,423,979 |
| Issue grants | 423,109,793 | 422,209,130 |
| ROB-full cycles | 118,549,488 | 116,882,013 |
| Measured cycles | 495,877,773 | 494,083,780 |
| Total instructions / total cycles | 0.477542 | 0.479276 |
| Estimated suite time, ms | 325.5633 | 324.3855 |

Of 1,039,023 eligible pairs 736,475 (70.88%) share a grant, cutting
retired groups by 0.311% and cycles by 0.362%. Thirteen programs improve.
Nine tie. The single executed site in crc32 yields 175,104 eligible
pairs and zero folds. Dhrystone folds all 20 and saves zero cycles.
In edn 356,488 of 360,800 fold and 845,072 cycles disappear. The
same 15,053,569 redirects and 9,669 forwarded loads occur in each run.
Keep this setting optional given the cost.

We linked the controls with GNU RISC-V GCC 14.2.0. Use the named
object files in the script. An earlier one-step link left a random
temporary name in the ELF file symbol. Three independent rebuilds
with named objects gave byte-identical ELFs, identical loadable data
and identical signatures, instruction traces and grants.

The three separate controls at `0ae3adf` are designed to expose the
mechanism. Their times are excluded from every suite comparison.

| Program | ISA | Pairs | Folds | D7 to indexed cycles | With variable waits |
|---|---:|---:|---:|---:|---:|
| index_chain | 912 | 256 | 256 | 3,271 to 2,373 | 4,044 to 3,146 |
| index_stream | 2,710 | 768 | 512 | 7,501 to 7,495 | 9,812 to 9,806 |
| index_edges | 43 | 2 | 1 | 77 to 75 | 102 to 102 |

In the pointer chain the next address depends on the load. First
two pairs retire at 21/25 and 33/37 on D7 versus 21/21 and 29/29.
The stream keeps the ordered port busy even after removing a grant
from four of six sites. Two pairs span packets. Check each PC's
grant, exact Spike stream, signature and checksum before interpreting IPC.

## Mapped cost

Use [the matched ASAP7 setup](README.md) with Yosys 0.52, ABC and
OpenSTA 3.1.0. RVT TT 0.70 V, 25 C, 2 fF, 50 ps input transition,
ideal 1,000 ps clock, zero IO delays, internal storage mapped to cells,
scratchpad external. The longest register path remains `pending_1[2]`
to `read_1_u_decoded_op_pc[0]`, 45.1719 ps clock-to-Q + 590.4751 ps
logic + 20.8924 ps setup = 656.5394 ps (1,523.14 MHz). Peak fanout
10, buffers 227.5086 ps included. The interface path from `pending_2[3]`
to `events_pending[4]` takes 656.6404 ps (1,522.90 MHz). Suite estimates
use cycles times register period. No placement, parasitics, power or
silicon frequency measurement.

| Mapped metric | D7 | Indexed |
|---|---:|---:|
| Cells | 209,873 | 224,729 |
| Flops | 22,917 | 24,731 |
| Area in square micrometers | 19,778.33862 | 21,167.71056 |
| Completion write, ps | 632.9320 | 623.9609 |
| Head bank capture, ps | 401.8593 | 478.1824 |
| Match registers, ps | absent | 390.1182 |
| Descriptor capture, ps | absent | 453.1993 |

Independent group maxima cannot be summed. The bank path grew by
76.32 ps but stayed below selection. Descriptor and match storage
cost 1,814 mapped flops net and total area rises 7.02%.

## Reproduce

Use the [call study prerequisites](FUSION.md#repeat-the-comparison),
including `BOOK`, the original Chapter 19 study and an absolute writable
`scratch` with room for 6.63 GB of retirement data plus two mappings.
From the repository root run the following. Each gate checks lint, sbt,
40 architectural ELFs against Spike with immediate responses and the
same 40 again with variable waits. These tests do not certify the ISA.

```bash
set -euo pipefail
export LC_ALL=C
pd="$PWD/physical_design/asap7"
cfg="$PWD/rtl/DeepNyte/rv32i"
study="$PWD/tests/sim/issue_study"
export ASAP7_OUT="$scratch/mapped"
mkdir -p "$scratch/streams"
python3 -B "$study/test_data_pairs.py" -v
for core in drain indexed; do
  bash tests/sim/check_window.sh "$core"
  D7_CALL_COUNTS=1 JOBS=4 python3 -B "$study/window.py" "$core"
  "$pd/map.sh" "$core" RiscvSpeculative "$cfg/generated/$core"
  "$pd/sta.sh" "$ASAP7_OUT/$core"
  python3 "$pd/budget.py" "$ASAP7_OUT/$core" "$scratch/budgets/$core"
done
python3 - "$scratch/streams" "$BOOK" <<'PY'
import json, subprocess, sys
from pathlib import Path
out, book = map(Path, sys.argv[1:])
build = Path("tests/sim/build")
data = build / "study"
for name, row in json.loads((data / "manifest.json").read_text()).items():
    root = book / "src/test/resources/benchmark" if name == "rv32i_bench" else data
    with (out / (name + ".raw")).open("wb") as stream:
        subprocess.run([build / "drain_sim", "--bin", root / (name + ".bin"),
                        "--tohost", str(row["tohost"]), "--max-cycles", str(row["limit"]),
                        "--log", out / (name + ".log")], stdout=stream, check=True)
PY
python3 -B "$study/data_census.py" "$scratch/census.csv" --saved "$scratch/streams"
bash tests/sim/check_indexed.sh "$scratch/controls"
python3 -B "$study/indexed_report.py" --census "$scratch/census.csv" \
  --controls "$scratch/controls" --liberty "$ASAP7_LIB" --lef "$LEF" \
  --mapped "$ASAP7_OUT" --budgets "$scratch/budgets" --out "$scratch/tables"
```

The report at `604564f` checks the manifest, raw counters, matching
retirement hashes, port constraints, mapped inputs and timing records.
It emits `census.csv`, `suite.csv`, `controls.csv`, `timing.csv` and
`stages.csv`. Existing validated D7 streams can be reused with `--saved`.
Keep all build products outside source control.
