# Moving the recovery decision earlier without moving retirement

[Checkpoint](CHECKPOINT.md) is the reference at
[7bb062f](https://github.com/Ypologist/KryptoNyte/commit/7bb062f6403e5c6144a85a06e1d3e473c0550820).
[1e009c6](https://github.com/Ypologist/KryptoNyte/commit/1e009c63bf9f92423d4a6c02550b5ca15248c3c8)
changes the work on either side of the writeback register in
[RiscvSpeculative.scala](../../rtl/SpecuNyte/rv32i/src/main/scala/scabook/riscv/RiscvSpeculative.scala).
Use `Window.stagedCut` with the original 32 slots, 80 names and RAS8.
The four issue lanes, predictor, one data port and program order stay fixed.

```text
checkpoint   WB | select branch, compare ages, check older stops, trim, redirect | restore
prefix   form inclusive masks, count candidates | select, remove popped row, veto | restore
```

A retained physical slot is identified by its circular age. A mask
computed before the register must clear a row popped on that edge,
even if its index was immediately reused. A coincident terminal event
can allow a provisional local discard. It vetoes visible redirection
and holds the PC. Full cleanup dominates the pending restore. The
assertion checks equivalence of visible repair with the original
decision for every edge. Only a retiring store can update memory.
Dispatch records writer bits to count surviving destinations. In this
specific configuration, 32 committed names + 32 speculative writers
+ two pending groups of four + four delayed releases leave at least
four free names. An assertion checks the bound each cycle. Allocation
still uses the actual free bitmap.

## Compare the same work

| Design | Original cycles | Weighted IPC | Register ps | All ps | Cell µm² | Estimated ms |
|---|---:|---:|---:|---:|---:|---:|
| Ahead | 438,030,354 | 0.5406 | 660.4660 | 660.4660 | 22,433.23 | 289.304 |
| Checkpoint | 420,186,075 | 0.5636 | 1,129.9651 | 1,129.9651 | 27,067.20 | 474.796 |
| Prefix | 420,186,075 | 0.5636 | 792.4259 | 792.4259 | 27,103.87 | 332.966 |

The original 22 retire 236,802,283 instructions. All 43 image hashes,
ordered trace hashes, results, cycles and reported event counters
match Checkpoint, including its delayed load example. The 21 O3
programs take 413,419,430 cycles and 327.604 ms with Prefix.
Neither checkpoint design beats Ahead on any of the 43 images at
its own mapped clock. Keep this cut for teaching. The original
time budget against Ahead is 688.51 ps per cycle.

At the [matched ASAP7 RVT TT point](README.md), 0.70 V, 25 °C,
2 fF, 50 ps input transition and zero I/O delays, the 1,000 ps
ideal-clock map now has 289,007 cells and 30,802 registers. The
limiter moved from head to restore. `restore_REG` to `pc[8]` takes
45.1719 ps C-Q + 738.7818 ps logic + 8.4723 ps setup. Four buffers
consume 298.3306 ps of that logic. Other paths reach 743.6236 ps
to the PRF, 732.3444 ps to issue and 711.4523 ps to rename.
No placement, extracted wires or silicon frequency are implied.

## Repeat

Use the [Checkpoint procedure](CHECKPOINT.md), including its Ahead inputs.
Replace the configuration name `checkpoint` with `prefix` in the gate,
map, STA, budget and retirement commands. Use `prefix_sim` and a
separate output directory. The final command is

```bash
python3 "$study/checkpoint_report.py" --name prefix --work "$W" \
  --reference "$ILP/observations.csv" --mapped "$ASAP7_OUT" --budgets "$W/budgets" \
  --liberty "$ASAP7_LIB" --lef "$LEF" --controls "$W/results" --out "$W/results-prefix"
```

The gate covers four Scala cases, Verilator lint, the same 40
RV32I architectural ELFs against Spike at zero and variable waits
and eight directed ELF runs. Compare both suite CSVs keyed by
build and program. Only the design label, clock, time and speedup differ.
