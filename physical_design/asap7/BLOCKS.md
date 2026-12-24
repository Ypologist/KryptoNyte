# Predicting successive packets on DeepNyte

This experiment follows [Tag](RELAY.md) at
[02fb964](https://github.com/Ypologist/KryptoNyte/commit/02fb96469d66876ef0f6092d33ee1c03080bddc9).
Tag already fetches down a predicted path, renames and issues out of
order, and can hold several unconfirmed branches. The question is how
quickly it can supply **another** block and how much the next block can
do before an earlier load reaches the head.

## What stays fixed

Use one RV32I hart, one four-word instruction port, eight four-entry ROB
rows, 80 physical registers, four age-ordered issue banks, two-clock ALU
grant spacing on a chain, four retirement positions, 64 bimodal counters
and an eight-entry return stack. The front end still follows at most
one predicted exit per packet. A control can fall through within a
packet. A packet and a basic block are different units. No instruction
fusion, product hardware, extra data port, new opcode or privileged trap
handling is enabled.

[GenerateDeep.scala](../../rtl/DeepNyte/rv32i/src/main/scala/scabook/riscv/GenerateDeep.scala)
selects these [Window parameters and Chisel paths](../../rtl/SpecuNyte/rv32i/src/main/scala/scabook/riscv/RiscvSpeculative.scala).
The pipeline keeps its twelve stages through completion read.

| Generator | routes | probeLoads | What changes |
|---|---:|---|---|
| `tag` | 0 | false | Prior processor and timing control |
| `tagwatch` | 0 | false | Passive observation for matched pilots |
| `tandem` | 32 | false | Predict a packet successor during fetch |
| `scout` | 0 | true | Forward one speculative scratch value |
| `coupled` | 32 | true | Both controls |

### Tandem, [8762f29](https://github.com/Ypologist/KryptoNyte/commit/8762f29d833a4445c439b8da48d14aa0ae3143a5)

```text
                    t           t+1               t+2
Tag fetch           A           A+16 (discard)    B
Tandem fetch        A           B                 C
Tandem decode       previous    A validates B     B validates C
Tandem rename       older       previous          A
```

This example assumes two correct nonsequential predictions and no
backpressure. The table accepts powers of two from 4 through 128. Each
valid entry holds the remaining packet-PC tag and 30 target bits. The
low word-index bits select the entry. The tentative edge has a one-packet
checkpoint in `fPc` and `fall`. The existing decode predictor still chooses
the first predicted exit. If `pc` differs from that target or the saved
fall-through, `retry` cancels the tentative packet in `fMask`, redirects
`fetchNext` and keeps the current packet. That tentative packet never
renames. A stalled fetch holds its checkpoint. A parked WB target has
priority. No second instruction port or packing across a taken exit is
assumed.

Past that boundary several validated predictions may be unresolved.
The ROB records outcomes in program order. The oldest retiring correction
owns the PC. Cleanup restores the committed rename map, ownership and
return stack, even if a younger WB target was parked first. This is
one committed recovery point and one fetch retry point, without
per-branch map copies or a selective EX flush. An older precise fault
takes precedence.

Only committed outcomes train the table. At retirement select the
first accepted lane. Register `source` and `bias`, then register
`routeBase = (source >> 2) - bias`. This reconstructs the original
packet base even after a partial retirement. Two registers also carry
the winning target, `learn` and `jump`. A jump installs its entry.
A sequential pop invalidates only a matching tag.

### Scout, [12db074](https://github.com/Ypologist/KryptoNyte/commit/12db074913f36a39ee44af9a611f8dcf07a19b98)

```text
Tag      load WB -> wait for head -> binding read -> registered load write
Scout    load WB -> idle-port peek -> registered load write -> consumer
                       later head -> binding read -> confirm or fault
```

At dispatch `Scheduled.priorStores` includes all older stores, including
earlier lanes in that row. `sent` and `retired` count modulo 64. The
difference cannot wrap through 64 live stores in this 32-entry window.
A live load prevents a younger store from retiring past it. Equality
at WB therefore excludes **every** older store, including unresolved
addresses. A stall or fault does not count as a successful store. Cleanup
resets both counters. An existing exact store bypass is still legal.

WB chooses at most one eligible, nonfaulting load with a nonzero
destination. The following clock can use the idle data pins. An ordered
request, including a held or forwarded one, always wins. A refusal
or preview error discards the opportunity. `preview` and `io.mem.valid`
are mutually exclusive. A preview asserts no write mask. A successful
read clears the busy bit and feeds the existing registered load write
port. No speculative access can commit, take a trap or update memory.

**Memory contract.** Set `permitPreview` only for private stable
side-effect-free RAM in [0x80000000, 0x80400000). The byte-window
adapter also excludes starting addresses in the last three bytes.
One idle access returns combinational data with ready asserted. There
are no other writers, DMA, device reads, cache or coherence effects.
This is an opt-in direct-memory experiment. Keep permission low for a
bus with observable reads or data that can change between reads.
There is no stale-value replay facility. Binding reads still observe
the normal variable wait and error handshake. Only those reads may
retire or fault. A faulting load and all younger instructions lose
their speculative results even if a dependent ALU has already issued.

### Why check an apparently redundant busy clear?

A directed fault case first exposed the old assertion that every
ordered load clears a busy destination. An already-previewed load
performs an idempotent second clear. The
[verification layer](https://github.com/Ypologist/KryptoNyte/commit/9ce52641e0b10192829a7c771c5e1cbe9db95d7c)
tracks the outstanding early names independently. Exactly the
confirmed destination may be clear at ordered completion. None may
be free, allocated again or in the committed set. A preview on a
miss edge can write an uncommitted name during cleanup. Allocation
is disabled on that edge and resumes later. The two-wide selective
redirect policy is excluded by configuration. The
[parameter tests](https://github.com/Ypologist/KryptoNyte/commit/f7fdd43e85f43ea910db89d2e474ad8a2a5c922a)
also guard the three-bit observation row index.

## Evidence and counter definitions

The [observer](../../tests/sim/issue_study/block_counters.h) reads
combinational signals via Verilator, without extra mapped debug pins.
The two preview pins are functional. Counts include speculative work.
In each test the end is the accepted mailbox write. An extra grant
can be wrong-path work or work still in flight at the end.

* `multi` and `multiTaken` count active edges with at least two dispatched
  controls or predicted exits through the WB edge. These counts precede
  removal on WB. Cleanup clears the masks and an old row leaves before
  a same-edge replacement. A packet has at most one predicted exit.
* `follow` counts nonsequential decode predictions with the next PC
  already supplied. `retry` includes missing hints and disagreements,
  including false taken hints. These compare IF with decode. Accuracy
  against the ISA is measured separately by retirement corrections.
* Let R be the number of sampled ready entries still pending. On an
  active edge with R positive, 4 minus min(4,R) positions lacked
  candidates. `constrained` counts min(4,R) minus actual grants.
  It measures issue position loss at fixed readiness. Granting a
  different instruction would change later readiness.
* Give all four positions to cleanup first, then all four to an
  active edge with no ready candidate. Divide the rest into scarce
  candidates, bank losses, excess grants and retired instructions.
  The last two split the grant count over the run. Recovery intervals,
  ROB pressure, preview events and stalls overlap this accounting.
* `peekable` includes speculative WB candidates. `storeClear` excludes
  pending older stores. `offers` also reflects one selection and
  cleanup. `previews` counts successful deliveries. The observer checks
  each surviving `rereads` address and word against the original value.
  `lead` sums distances to binding reads. Overlapping distances cannot
  be subtracted from elapsed time.

## Mapped timing and directed observations

Use ASAP7 RVT TT, 0.70 V, 25 °C, 2 fF, 50 ps input transitions,
zero I/O delays, one ideal 1,000 ps clock and the unchanged flattened
mapping script. Each path includes clock-to-Q and setup. Register
and all-path maxima agree here. The area is mapped cell area.
Instruction and data RAM are external. No memory-macro delay,
placed wire delay, clock tree, power or silicon frequency is measured.

| Core | Grant capture ps | Write ps | Register ps | All ps | Cells | Flops | Area µm² |
|---|---:|---:|---:|---:|---:|---:|---:|
| Tag | 630.014 | 529.217 | 679.4829 | 679.4829 | 248486 | 25274 | 23211.608 |
| Tandem | 630.014 | 599.953 | 988.3152 | 988.3152 | 261212 | 27220 | 24581.647 |
| Scout | 638.134 | 739.980 | 845.1636 | 845.1636 | 250945 | 25650 | 23485.901 |
| Coupled | 638.134 | 741.588 | 988.2696 | 988.2696 | 263656 | 27596 | 24853.987 |

The Tag path goes from `results_1_data[27]` to the completion array.
In Tandem `pc[5]` to `pc[20]` takes 51.6479 + 928.1903 + 8.4769 ps,
including 326.4401 ps in five buffers. Coupled follows the same
endpoints in 51.6479 + 928.1449 + 8.4767 ps. The route training path
from `routeBase[4]` to `routeDest_0[0]` takes 981.9733 ps in both.
Changing only the read would leave that second constraint.
In Scout `active_discard` to `stack_1_words_0[24]` takes
55.0280 + 770.0381 + 20.0972 ps. A changed load-port selection
shares retirement controls with stack updates. Even the unmodified
stack logic can map differently after fanout and buffering change.
A separate 739.9796 ps path ends at `data_4[8]`. Peak fanout on each
new worst path is ten.

All four settings sustain 8,192 consecutive four-retire clocks on
32,768 independent ADDIs. Eight independent FIR outputs using only
shift-free additions and subtractions retire 7,168 instructions in
1,792 clocks. Loading samples takes 5,248 clocks for 8,704 instructions.
Storing outputs as well takes 7,232 for 9,856. Those three cycle counts
are unchanged. Head service is still mandatory. For the separate
compiled O1 filter, the same 450,738 instructions take 332,202 clocks
on Tag, 307,627 on Tandem, 330,793 on Scout and 306,218 on Coupled.
Tag takes an estimated 225.726 µs versus Coupled at 302.626 µs.

## Reproduce the measurements

Use [the earlier Tag environment](RELAY.md#replay), on a little-endian
Linux host with Python 3.11 or later and pyelftools. Use the same RV32I
`IMAGES` and `ILP` input directory. Set `CHAPTER` to the parent of
`ILP`. Use the [trace procedure](https://github.com/glossner/Structured_Computer_Architecture/tree/23967d8c27c14e9057aaf49d6ebcdddf5547da46/Latex/chapter19/d7audit)
for `STREAMS/{o1,o3}/PROGRAM/retire.raw`. The scanner checks each digest.
Use the [public filter driver](https://github.com/Ypologist/KryptoNyte/tree/0e41e263f96332c09a7616fe18cadf9d76f53c4f/tests/sim/issue_study/d7mul)
for `PRODUCTS`. Run its `build.py --set fir` with the documented
environment to prepare `FILTERS/{o1,o3}/fir/i/code.{bin,elf}`.
Only the RV32I software images are used in this study. Keep the
multiply-capable [Flow32 comparison](https://github.com/glossner/Structured_Computer_Architecture/tree/23967d8c27c14e9057aaf49d6ebcdddf5547da46/Latex/chapter19/products/flow)
separate.

Use absolute paths, the prepared matched TT library and new scratch `W`.
The workloads start cold in independent processes. Preserve the original
22 images, including the archival DSP program, and keep the rebuilt 21
at O3 as their own cohort. The FIR kernels above are separate diagnostics.

```bash
set -euo pipefail
export LC_ALL=C ASAP7_OUT="$W/mapped"
mkdir -p "$W/tmp"
export TMPDIR="$W/tmp"
p="$PWD/rtl/DeepNyte/rv32i"
s="$PWD/tests/sim"
t="$s/issue_study"
pd="$PWD/physical_design/asap7"
ref="$ILP/observations.csv"
c++ -O3 -std=c++17 -Wall -Wextra -Werror "$t/block_profile.cpp" -o "$W/scanner"
python3 -B "$t/block_scan.py" --scanner "$W/scanner" --streams "$STREAMS" \
  --reference "$ref" --out "$W/sizing.csv"
(cd "$p" && sbt 'runMain scabook.riscv.GenerateDeep tagwatch')
ISSUE_WIDTH=tagwatch bash "$s/build_issue_sim.sh"
for core in tandem scout coupled; do
  bash "$s/check_window.sh" "$core"
  python3 -B "$t/cadence.py" --build "$s/build" --out "$W/$core/focused" "$core"
  "$pd/map.sh" "$core" RiscvSpeculative "$p/generated/$core"
  "$pd/sta.sh" "$ASAP7_OUT/$core"
  python3 -B "$pd/budget.py" "$ASAP7_OUT/$core" "$W/budgets/$core"
done
python3 -B "$t/block_pilot.py" --images "$IMAGES" --build "$s/build" \
  --reference "$ref" --out "$W"
python3 -B "$t/block_filters.py" --images "$FILTERS" --products "$PRODUCTS" \
  --chapter "$CHAPTER" --build "$s/build" --out "$W"
for core in tandem scout coupled; do
  python3 -B "$t/retirement.py" --images "$IMAGES" --reference "$ref" \
    --sim "$s/build/${core}_sim" --out "$W/$core/suite" --jobs 2
done
```

The sizing replay ends packets at four words or a nonsequential
successor. It trains immediately and sees only the correct path. A taken
branch to the next word is indistinguishable from fall-through in that
test. For O1, 16, 32, 64 and 128 entries supply respectively 31,661,010,
32,739,006, 33,992,319 and 35,122,390 of 45,407,061 nonsequential
successors. At 32 entries 4,647,361 sequential successors would have
received an unnecessary target. The 32-entry pilot captures about 93%
of the 128-entry hits at a quarter of its entry count. The other sizes
are trace points only. Neither the scoring nor the selected size
implies optimality.

The block pilot disables early values with `D7_NO_PEEK=1`. It compares
all shared counters, images and retirement hashes against the matching
control. The filter driver independently checks the 1,024 arithmetic
results and store stream in the unrolled programs, and uses the product
study's symbol-based entry/return boundaries and numerical checker on
the compiled programs. Timing excludes setup and termination in both
cases. See the distinct full-program totals in the collector output.
