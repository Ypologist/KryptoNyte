# How much in-order issue width helps one RV32I thread?

Two slots capture most of the available parallelism in this design. For
the 22 images, the geometric mean gain in instructions per cycle (IPC)
is 28.2% from one slot to two, 7.0% from two to three and 1.6% from three
to four. Four slots deliver the highest IPC. One gives the highest IPC
per unit of mapped area. I would keep the two-slot core as the teaching
baseline and use it to study the cost of waiting for dependent instructions.

## Measured RTL results

Each image has equal weight in these geometric means. Utilization is
retired instructions divided by cycles and available slots. Sampling
includes startup, initialization, warmup, validation and the first nonzero
result store. The combined FIR and dot product image counts once.

| Slots | IPC | CPI | Utilization | Speedup at equal clock | Embench-only IPC |
|---:|---:|---:|---:|---:|---:|
| 1 | 0.7482 | 1.3366 | 74.8% | 1.000 | 0.7512 |
| 2 | 0.9594 | 1.0423 | 48.0% | 1.282 | 0.9686 |
| 3 | 1.0263 | 0.9744 | 34.2% | 1.372 | 1.0325 |
| 4 | 1.0431 | 0.9587 | 26.1% | 1.394 | 1.0493 |

All 88 simulations matched the per-image result and instruction count
from Spike. The four complete retirement streams matched by SHA-256 for
each image, including PC, instruction, destination, write data, memory
address, store mask and store word. Each width retired 236,802,283
instructions. CoreMark and Dhrystone are short teaching runs. No official
benchmark scores are inferred.

| Image | Retired | 1-slot cycles | 2-slot cycles | 3-slot cycles | 4-slot cycles |
|---|---:|---:|---:|---:|---:|
| Dhrystone 2.1, 20 runs | 13,826 | 19,958 | 15,805 | 15,714 | 15,026 |
| CoreMark 1.0, one iteration | 874,891 | 1,160,199 | 909,894 | 813,483 | 810,307 |
| FIR and dot product | 6,511 | 8,774 | 7,426 | 6,385 | 6,379 |
| aha-mont64 | 11,007,928 | 13,100,881 | 8,563,309 | 7,156,118 | 6,958,092 |
| crc32 | 7,355,994 | 8,582,441 | 6,130,451 | 5,604,963 | 5,429,857 |
| cubic | 29,704,168 | 42,253,674 | 33,187,106 | 32,040,901 | 31,520,173 |
| edn | 57,873,675 | 82,257,262 | 64,473,527 | 63,816,589 | 63,575,728 |
| huffbench | 2,938,488 | 3,964,857 | 3,043,945 | 2,928,680 | 2,860,482 |
| matmult-int | 29,754,233 | 44,725,868 | 35,868,271 | 35,316,940 | 35,315,997 |
| minver | 13,629,081 | 19,652,037 | 15,429,936 | 14,753,619 | 14,545,595 |
| nbody | 26,236,312 | 37,842,414 | 29,864,970 | 28,938,728 | 28,539,539 |
| nettle-aes | 3,662,985 | 3,767,575 | 2,299,130 | 1,862,469 | 1,732,433 |
| nettle-sha256 | 4,776,339 | 5,362,822 | 3,683,462 | 2,971,350 | 2,866,632 |
| nsichneu | 2,003,412 | 3,095,036 | 3,094,993 | 3,094,980 | 3,094,978 |
| picojpeg | 4,882,102 | 6,026,390 | 4,639,117 | 4,329,792 | 4,288,604 |
| qrduino | 5,837,537 | 7,706,940 | 6,137,388 | 5,939,787 | 5,898,323 |
| sglib-combined | 2,835,192 | 4,001,864 | 3,436,287 | 3,329,919 | 3,318,967 |
| slre | 2,975,775 | 3,890,006 | 3,311,566 | 3,213,992 | 3,157,715 |
| st | 17,635,665 | 25,312,124 | 19,950,015 | 19,274,933 | 19,052,013 |
| statemate | 1,578,763 | 2,090,022 | 1,783,181 | 1,779,235 | 1,773,340 |
| ud | 4,800,357 | 6,285,874 | 4,595,022 | 4,229,705 | 4,210,473 |
| wikisort | 6,419,049 | 9,312,210 | 7,360,127 | 6,925,612 | 6,852,487 |

The fourth slot gave nettle-aes a further 7.5% throughput gain. It saved
only two cycles on nsichneu. Across the whole run just 5,893,504 of
245,823,140 cycles retired four instructions. The following counts are
millions of cycles, summed across images. The issue logic records the
first reason a group ended, so a cycle in the RAW or port column may still
issue some instructions. These columns cannot be interpreted as individually
recoverable stalls.

| Slots | Cycles | Full issue | RAW | WAW | Single port | Control split | Load use | Redirect | Refill |
|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| 1 | 330.419 | 236.802 | 0 | 0 | 0 | 0 | 2.801 | 45.408 | 45.408 |
| 2 | 257.785 | 72.903 | 34.990 | 0 | 6.921 | 48.288 | 3.866 | 45.408 | 45.408 |
| 3 | 248.344 | 29.066 | 50.757 | 0 | 7.714 | 65.772 | 4.219 | 45.408 | 45.408 |
| 4 | 245.823 | 5.894 | 70.847 | 0 | 7.832 | 66.168 | 4.266 | 45.408 | 45.408 |

The shared fall-through policy encounters 61,274,448 conditional branches,
38,977,697 taken, and 6,430,327 jumps. Each redirect costs a flush and a
refill. Activity in the front end at termination can include younger work
beyond the last sampled retirement. Each core committed 11,181,431 loads
and 5,604,171 stores with zero external wait cycles. Register dependencies
and control flow constrained group size more often than the single data port.

## Core cost and timing sensitivity

| Slots | Cell area (µm²) | Data arrival (ns) | Setup period (ns) | Estimated Ginst/s |
|---:|---:|---:|---:|---:|
| 1 | 15,592 | 2.7874 | 2.8281 | 0.265 |
| 2 | 25,089 | 3.3565 | 3.3965 | 0.282 |
| 3 | 36,923 | 3.6161 | 3.6567 | 0.281 |
| 4 | 48,348 | 3.5264 | 3.5665 | 0.292 |

Yosys 0.52 flattened the generated cores and mapped flops and logic with
ABC buffering and sizing, a BUF_X1 driver and 5 fF load. OpenSTA 2.0.17
used Nangate45 typical (1.1 V, 25 °C), a 10 ns reference clock, 50 ps
input transitions, zero input/output delay and 5 fF output loads. Each
worst path was register to register. Setup period is 10 ns minus worst
setup slack. Dividing measured IPC by this period gives a sensitivity
estimate. The small reversal between three and four slots is specific to
this mapping. The comparison excludes memory arrays, scratchpad access
delay, placement, clock distribution and extracted interconnect. No silicon
frequency or timing closure is established.

## Separate Chapter 19 cache reproduction

The original O1 profiling inputs reproduced 15,806 Gshare cycles for
Dhrystone and 957,453 for CoreMark. The original directory had no Embench
images or profiling records. Embench 1.0 contains all 19 programs including
the chapter's Minver. This is a new build. The historical Embench cache
table **did not reproduce**. For example, nsichneu's new flat image is
17,768 bytes. The reported 48 KiB footprint cannot be assumed for this build.

| Gshare CPI | Direct | L1 only | +64 KiB L2 | +128 KiB L2 | +256 KiB L2 |
|---|---:|---:|---:|---:|---:|
| Dhrystone | 1.1432 | 1.5699 | 1.6126 | 1.6126 | 1.6126 |
| CoreMark | 1.0944 | 1.1373 | 1.1371 | 1.1371 | 1.1371 |
| nsichneu | 1.5412 | 21.6519 | 3.5698 | 3.5698 | 3.5698 |
| New Embench geometric mean | 1.1525 | 1.9741 | 1.2951 | 1.2951 | 1.2951 |
| Chapter 19 Embench geometric mean | 1.12 | 4.82 | 1.86 | 1.34 | 1.21 |

Direct cycles come from the pinned Gshare core. The other columns model
serial miss penalties on its fetch stream excluding stall and flush cycles
and on its data requests. Cold separate 4 KiB, two-way L1 caches use 32-byte
lines. Each L1 miss adds 100 cycles without L2. With a unified eight-way tree
pseudo-LRU L2, add 10 per L1 miss and 100 per L2 miss. Count an access by
its starting address, with write allocation and no extra dirty eviction
penalty. All three L2 sizes had equal misses for these inputs. This is cache
trace replay, separate from the four direct-memory RTL measurements.

## Reproduce the study

Use the tools in [README](README.md). Set `BOOK` to the Chapter 19 Chisel
root with the original resources, `ORIGINAL` to the original benchmarks
directory containing `bench.ld`, `binaries`, `dhrystone` and `coremark`,
and `EMBENCH` to a clean [Embench 1.0 checkout](https://github.com/embench/embench-iot/tree/0466a18e4f6b47e19598d7c6ba72916d54b68f65).
The `PICOLIBC` root must contain `include` and `lib/rv32i/ilp32` (1.8.10).
Use RV32I libgcc 14.2.0 and Clang, LLD and llvm-objcopy 21.1.8. Set
`LIBERTY` to the absolute path of the [Nangate45 typical library](https://github.com/The-OpenROAD-Project/OpenROAD-flow-scripts/blob/7c931f87e6721e37d180ea049f6812710115e21e/flow/platforms/nangate45/lib/NangateOpenCellLibrary_typical.lib).

From the repository root with Python 3.10+ on Linux, run

```sh
tests/sim/check_issue.sh
python3 tests/sim/issue_study/build.py
python3 tests/sim/issue_study/measure.py
python3 tests/sim/issue_study/gshare.py
tests/sim/issue_study/map.sh
python3 tests/sim/issue_study/report.py
```

The original freestanding RV32I/ILP32 flags and linker script at `-O1`
reproduced both textbook C images byte for byte. Embench uses the same
compiler settings, unmodified per-program validation, CPU_MHZ=1 and
WARMUP_HEAT=1. The checked 356-byte `rv32i_bench.bin` combines a 16-point
four-tap FIR and a 16-element dot product and returns 1,809. Its source
build was unavailable. Hardware Zmmul and `dsp_bench.bin` are excluded.
Multiplication runs in software. Each core uses identical ALUs, a
width-sized contiguous fetch window, the same ideal 4 MiB zero-filled
direct memory at 0x80000000 and one byte-window data transfer per cycle.
CoreMark's static buffer begins at 0x80002ef1. Its unaligned accesses
require this textbook memory behavior. Spike enables unaligned data
access with `rv32i_zicclsm` for this reference run only. The separate
architectural gate uses strict RV32I.

The scripts leave the validated manifest, raw counters, `widths.csv`,
netlists and timing reports under ignored `tests/sim/build/study`.
The original images, third-party sources, library and generated products
are external prerequisites or local build products.
