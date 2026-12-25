# Seven full groups, then one empty clock

[DeepNyte and Retimed](https://github.com/Ypologist/KryptoNyte/tree/9f931189828efd24105db3e6f75d7ba4a48270e8)
have ten stages through completion, an independent commit path, two
head snapshots, a 32-instruction ROB and four issue banks. A stream of
independent writers retires 3.5 instructions per clock. To find the
first missing packet, look upstream of the empty retirement.

```text
Retimed clock     11 12 13 14 15 16 17 18 19 20 21
ROB rows in use    6  6  5  5  5  5  5  5  6  6  5
name shortage      1  0  0  0  0  0  0  0  1  0  0
grants             4  4  0  4  4  4  4  4  4  4  0
retired            4  4  4  4  4  4  4  0  4  4  4
```

## Give rename one packet of headroom

[GenerateDeep.scala](../../rtl/DeepNyte/rv32i/src/main/scala/scabook/riscv/GenerateDeep.scala)
at [3cd8736](https://github.com/Ypologist/KryptoNyte/commit/3cd8736571d59ed8139fa880c02666b85c840f27)
adds `DeepWindow.credit`. Start from the registered-write configuration.
Keep the timing of allocation, old-name release, retirement and recovery.
Set `extraRegisters = 4`. In [RiscvSpeculative.scala](../../rtl/SpecuNyte/rv32i/src/main/scala/scabook/riscv/RiscvSpeculative.scala),
`freeCount` counts names, `blockedPrf` requires a whole packet and
`blockedRob` checks rows separately. The map initially occupies 32
names. Rename can reserve names for packets that have yet to enter
the ROB. Four new names cover that shortfall without a new path from
a retiring old name to the allocator. All physical tags widen from
six bits to seven.

```text
old   32 mapped + 32 available → eight four-writer packets
new   32 mapped + 36 available → nine four-writer packets
both  rename → dispatch → eight ROB rows → in-order release
```

`CreditSpec` runs the common window tests. At
[6ce6259](https://github.com/Ypologist/KryptoNyte/commit/6ce6259a44c26e2ee6004ae3c53ba7133a3925e1)
the delayed-port test checks that all 36 names can be outstanding, that
release overlaps allocation, and that a blocked packet never allocates
twice. The core still checks the free count against the mask.

| Setting | 4,096 clocks | 32,768 clocks | PRF waits on long run | Consecutive full retirements | Incremental IPC |
|---|---:|---:|---:|---:|---:|
| Deep | 1,185 | 9,377 | 1,170 | 7 | 3.5 |
| Retimed | 1,185 | 9,377 | 1,170 | 7 | 3.5 |
| Credit | 1,039 | 8,207 | 0 | 8,192 | 4.0 |

Columns two and three give elapsed clocks including three mailbox
instructions after the stated number of ADDIs. Retimed's long-run
zero to four grant counts are 1176/1/0/1/8199, its retirement counts
1183/1/1/0/8192. Credit changes the zero bins to 6 and 13. All three
machines need 264 clocks for 64 dependent additions, 432 or 628
for 64 load/use pairs with no waits or variable waits, and 367 for
32 taken skips over stores. Credit leaves those dependencies in place.

## Cost and replay

Use the [common mapped setup](RETIREMENT.md), ASAP7 RVT TT at
0.70 V and 25 °C, 1,000 ps ideal clock, 50 ps input transition,
zero I/O delays, 2 fF output load, no routed nets. Compare new
elaborations of both settings. The 64-name replay has a different
source and netlist manifest from the historical report. It reproduces
the same duration, endpoints, cell count and area. It is one control.

| Setting | Cells | Flops | Area µm² | Register and all-path ps | Limit |
|---|---:|---:|---:|---:|---|
| Retimed | 249,615 | 22,641 | 22,185.65700 | 1,140.3964 | head → queue |
| Credit | 257,133 | 23,201 | 22,821.17004 | 1,168.8634 | head → completion |

From `head[0]` to `queues_3_ext.Memory[5][0]` the old path took
49.9044 + 1,071.7836 + 18.7085 ps. The new maximum to
`completion_3_ext.Memory[7][26]` takes 51.9148 + 1,095.9717 +
20.9770 ps. Both have peak fanout ten. The new circuit must save
more than 2.44% of baseline cycles to repay its longer period.

Set up `W`, `IMAGES`, `ILP` and the mapping environment as in the
[retirement experiment](RETIREMENT.md). Use separate output directories.

```bash
set -euo pipefail
export LC_ALL=C ASAP7_OUT="$W/mapped"
pd="$PWD/physical_design/asap7"
p="$PWD/rtl/DeepNyte/rv32i"
s="$PWD/tests/sim"
for name in retimed credit; do
  bash tests/sim/check_window.sh "$name"
  label=$name
  if [[ $name == retimed ]]; then label=credit64; fi
  python3 "$s/issue_study/retirement.py" --images "$IMAGES" \
    --reference "$ILP/observations.csv" --sim "$s/build/${name}_sim" \
    --out "$W/$label" --jobs 2
  "$pd/map.sh" "$label" RiscvSpeculative "$p/generated/$name"
  "$pd/sta.sh" "$ASAP7_OUT/$label"
  python3 "$pd/budget.py" "$ASAP7_OUT/$label" "$W/budgets/$label"
done
python3 "$s/issue_study/cadence.py" --build "$s/build" --out "$W/credit-controls" retimed credit
```

The new setting passed its sbt test, Verilator lint, 40 RV32I
architectural programs against Spike with a variable-wait second pass,
and the four directed programs at both delays. The dense allocation
test also passed after strengthening its assertions.

## Keep the throughput lesson, reject the runtime trade

The original 22 images retire 236,802,283 instructions. The 21
rebuildable images at `-O3` retire 232,590,208. Every pair matched
the expected result, binary hash, instruction count and ordered
retirement digest. No original image was replaced.

| Set | Names | Cycles | Total IPC | GM IPC | Mapped time ms |
|---|---:|---:|---:|---:|---:|
| Original | 64 | 420,067,081 | 0.563725 | 0.584421 | 479.042987 |
| Original | 68 | 420,012,997 | 0.563798 | 0.584562 | 490.937820 |
| O3 | 64 | 413,547,181 | 0.562427 | 0.573288 | 471.607716 |
| O3 | 68 | 413,472,036 | 0.562529 | 0.573512 | 483.292330 |

Eight original programs and six O3 programs save cycles. The
other 29 are unchanged. None finishes faster at the new mapped
period. On the original set, the PRF-full flag falls from 26,715,221
clocks to 9,352,257 while the ROB-full flag rises from 163,823,391
to 175,049,597. These are overlapping conditions. Packet admission
can run ahead of retirement for longer without changing the rate
at which the oldest instruction finishes. Only 54,084 clocks
disappear overall. Keep Retimed for the better elapsed time and
Credit to demonstrate uninterrupted throughput under dense writes.
