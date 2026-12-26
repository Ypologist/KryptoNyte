# Timing the packed DeepNyte scheduler

These are selectable educational trials. The earlier row-based Pivot64 remains the faster GU time control. Span64 retains the highest GU IPC in this comparison. The clock comes from pre-layout static timing. All retirements and cycle counts come from simulation.

## Where the time went

Use the original Span64 report with its original RTL. Follow the QN pin of `_3686436_` (second ticket, bit zero) through 173 mapped combinational arcs to D on `_3668683_` (ready bit 11). The clock-to-Q term is 48.5327 ps, the logic term 5971.4907 ps and setup 6.6520 ps. Rounding the reported slack yields 6026.6758 ps. The buffer at arc 164 drives `shiftAmount_12[3]` at 5785.9746 ps. In the emitted design the operand of this shift comes from the destination field selected for lane three. It decodes a name for wakeup.

In [PackedDeep.scala](../../rtl/DeepNyte/rv32i/src/main/scala/scabook/riscv/PackedDeep.scala), trace the store ticket through the store lookup and private-read validation. Failure can squash provisional consumers. That affects the next load offer, source readiness, priority and finally the registered destination mask. Intermediate identities follow from the RTL and surviving net names. The mapping is flattened.

## Controlled changes

Each row names the measured KryptoNyte source. The integrated generator at `e338f64e02eef136c3feb4603c69cbedeebff30d` reproduced the five measured generated-file manifests byte for byte. The initial pooled experiment named an offer register in every build, renaming four generated identifiers in prior configurations. Scoping it to Quay64 restored the original identities.

| Setting | Source | Comparison | Change |
| --- | --- | --- | --- |
| span64 | `f3ad0a46db0203a5800c11fe164ae231be0bf2f9` | turn64 | one adjacent Boolean or shift companion |
| arc64 | `f82e4e9b94dbf469b05d859c2589d14804013e00` | span64 | register two response and eleven write ports |
| bay64 | `2bd4f72cf2f6bc323930a77915446c551c252c93` | arc64 | stripe oldest selection and decode resident wakes |
| cove64 | `9a304f1b7b6a95d9c576378d9c155f653cb3fff6` | bay64 | parallel circular ranks and local tag comparisons |
| quay64 | `318fda99e3ba0dae037e1ee2487ff23e71d0aea5` | arc64 | segment ranks and qualify tentative offers at grant |

Read with [the parameter and replay contract](../../rtl/DeepNyte/rv32i/README.md#timing-the-packed-scheduler). Arc64 combines the response and writer cuts, so its result measures their joint effect. Bay64 restricts grant eligibility and moves fast wakeup to resident slots. Cove64 compares local tags, tests older candidates in parallel and bypasses the quota logic for eligible integer wakeups. It must match Bay64's grant policy. Quay64 returns to the full pool of Arc64, using unary occupancies from eight-slot segments and deferring the current redirect decision to final permission.

| Setting | Perf clocks | IPC | Validation clocks | IPC | R2R ps | All ps | µm² | Perf ms | Validation ms | Perf all ms |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| pivot64 | 20600437 | 1.352075 | 20689756 | 1.347547 | 1059.2509 | 1059.2509 | 59393.71 | 21.821 | 21.916 | 21.821 |
| span64 | 10618680 | 2.623051 | 10684878 | 2.609334 | 6026.6758 | 6026.6758 | 138377.13 | 63.995 | 64.394 | 63.995 |
| arc64 | 11754275 | 2.369635 | 11831442 | 2.356468 | 4142.5840 | 4142.5840 | 139944.93 | 48.693 | 49.013 | 48.693 |
| bay64 | 12433361 | 2.240210 | 12510879 | 2.228494 | 3851.0120 | 4068.8701 | 141001.20 | 47.881 | 48.180 | 50.590 |
| cove64 | 12433361 | 2.240210 | 12510879 | 2.228494 | 3059.5752 | 3250.4719 | 141644.80 | 38.041 | 38.278 | 40.414 |
| quay64 | 11754275 | 2.369635 | 11831442 | 2.356468 | 2966.2634 | 3044.7205 | 141759.30 | 34.866 | 35.095 | 35.788 |

The first two time columns use each program's measured cycles times that row's register period. The last column uses the worst setup path including interfaces. Both use ps divided by 1,000,000,000 for ms. The two original 100-iteration GU inputs retire 27,853,338 and 27,880,413 timed RV32I + Zmmul instructions. GCC 14.2.0, `-O3 -funroll-loops`, immutable image and retirement digests, the same timer calls, the same nonbinding scratch environment and one ordered transfer. Complete Spike streams include 27,865,900 and 27,893,064 instructions. Both sets of five native CRCs match, including final 988c and 844d in hex. Short execution times preclude an official score.

| Setting | R2R launch | Capture | Arcs | Peak fanout | Buffer ps | Selection ps | Prediction ps | Rename ps |
| --- | --- | --- | ---: | ---: | ---: | ---: | ---: | ---: |
| span64 | `ticket_1[0]` | `ready[11]` | 173 | 10 | 1162.3372 | 5880.5630 | 2885.8879 | 2968.6776 |
| arc64 | `cut_REG[1]` | `ready[72]` | 110 | 10 | 1107.8648 | 3880.7646 | 2888.9503 | 2785.3239 |
| bay64 | `cut_REG[1]` | `ex_3_a[2]` | 100 | 10 | 1044.3672 | 3851.0120 | 2854.2842 | 2970.2058 |
| cove64 | `cut_REG[2]` | `ex_3_a[2]` | 79 | 10 | 704.9565 | 3059.5752 | 2686.5765 | 2966.6951 |
| quay64 | `fetch[4]` | `stacks_ext.Memory[63][233]` | 79 | 10 | 785.4931 | 2854.1448 | 2660.2426 | 2966.2634 |

The stage columns use the same design and clock, restricted by capture register family. They are competing maxima. They must not be summed. The unrestricted check covers all flops. On Bay64 the all-path endpoint is `events_bypass`. Including it reverses the time ranking against Arc64.

## Testing the price of a faster clock

All four settings passed `bash tests/sim/check_window.sh <name>` with two Scala tests, Verilator lint, 40 integer and four multiplication ELFs against Spike twice including memory waits, and directed ELF tests. The integrated tests cover a denied read feeding a branch, an older accepted store and a later binding fault. Repeated fixtures and cumulative probes with 0, 6 and 19 added waits matched, including split-store and retry cases.

All trials sustain four independent ADDIs and products per clock and take 1,796 clocks for both 7,168-instruction assembly schedules. The dependent product interval is five clocks. The following compiled filters each check 1,024 outputs. O1 retires 9,999 kernel instructions and O3 retires 9,871, both with 4,096 products.

| Setting | O1 clocks | O3 clocks | O3 binding reads | O3 ROB-full clocks | O3 µs |
| --- | ---: | ---: | ---: | ---: | ---: |
| span64 | 3369 | 2949 | 74 | 369 | 17.773 |
| arc64 | 3230 | 2934 | 46 | 244 | 12.154 |
| bay64 | 3957 | 5440 | 345 | 1785 | 20.950 |
| cove64 | 3957 | 5440 | 345 | 1785 | 16.644 |
| quay64 | 3230 | 2934 | 46 | 244 | 8.703 |

Both compiled execution logs and six product grant logs are identical within each scheduling pair. Bay64 and Cove64 match on both full GU runs. Quay64 and Arc64 match on grant and retirement histograms, timing and architectural results. Quay64 can count a tentative source as ready on a redirect. The performance run records 146,479 more unbounded candidate observations and 25,123 more contention clocks, with exactly 30,549,378 grants on both.

## Physical scope

Use Yosys 0.52 and OpenSTA 3.1.0 with [the common constraints](core.sdc), [ABC recipe](core.abc), ASAP7 RVT TT at 0.70 V and 25 °C, a 1000 ps trial, zero I/O delays, 50 ps input transition and 2 fF load. Internal arrays map to standard cells. No external memory, wire parasitics or clock tree are included. No path exception is used to suppress a counter or interface. See the [normal test and timing commands](../../rtl/DeepNyte/rv32i/README.md#reproducing-a-trial).


## Decision and limit

Quay64 is the fastest of the four new cuts. On the performance input its mapped-time estimate is 45.52% lower than Span64 at a 2.44% increase in cell area. The admission interval of the successful dependent load is one clock longer, and the performance run exceeds the 2.4 IPC budget by 148,718 clocks. With the measured count, a tie with Pivot64 would require 1856.43 ps. Keeping the interface limit in view, Quay64 takes 35.788 ms at 3044.7205 ps compared with 34.866 ms at 2966.2634 ps for register paths alone.

The new limiting register path launches from fetch bit four and ends at bit 233 of slot 63's saved return stack. In the generated configuration the top eight bits of the 248-bit checkpoint contain validity. Bits 239 through 210 contain word seven. The stacked copies occupy 15,872 of 76,611 mapped registers. Even the original design had a 2968.6776 ps path to saved stack state. A separate investigation could stage predicted words before admission and checkpoint a pointer with versioned stack contents. It must preserve the program order of same-packet calls and returns, validate flush and wrap under nested redirects, and pay for any lost front-end bandwidth. Neither that change nor physical closure is demonstrated here.

Even eliminating the return-stack path alone would leave a 2854.1448 ps
path from slot 40's first operand tag to the issue register for the fourth
lane's second operand. The predictor training path is 2660.2426 ps.
Both exceed the break-even period at the measured cycle count. A deeper
pipeline would need a new grant, bypass and recovery schedule. This is
the stopping point for the bounded comparison.
