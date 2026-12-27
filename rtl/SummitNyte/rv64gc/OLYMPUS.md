# Published targets and the SummitNyte implementation

This comparison applies to the RV64GC Crest8-derived pooled Confluence
and [Relay8](../../../tests/sim/summit/RELAY.md) generators. A generator
field alone does not establish a sustained initiation rate. There is no
claim of matching the implementation of an Arm instruction, of a private
predictor algorithm or of an undisclosed pipeline depth.

## Reading the budgets

The [Vera white paper v1.12, Fig. 2, pp. 8–10](https://dam-cdn.nvd.orangelogic.com/AssetLink/lptf1ea6nbw67y10wro347r4a3biqt0w.pdf#page=8)
describes the front end and dependency acceleration. The [software guide
DP-12531-001v0.7 §§3–4](https://docs.nvidia.com/olympus-cpu-core-software-optimization-guide-dp12531-001v0-7.pdf#page=7)
distinguishes execution pipelines, operation latency and overlapping
dispatch limits. Use the [Vera tuning guide](https://docs.nvidia.com/dccpu/vera-perf-tuning-guide/vera-cpu-and-superchip.html)
for the cache, TLB and system comparison. These are complementary views.

| Question | Published target | Current hardware per physical SummitNyte core |
| --- | --- | --- |
| How much can the I-cache deliver? | 128 B/clock | Two 32 B block ports, up to 64 B/clock including both harts. Each primary access takes priority over the other hart's speculative successor |
| How many instructions reach the queue? | Up to 16 into 48 entries | Up to eight candidate instructions per successful block scan. A validated second packet can join the first. A 32-entry FIFO per context stores decoded records and supports fall-through |
| Decode, rename and commit | Ten decoders accepting fused instructions. The figure labels rename, allocation and commit at ten operations per clock | Two private variable-length scanners per context, an eight-wide allocation and retirement budget shared across contexts. A 16-candidate scan does not make this 16-wide |
| How many taken transfers? | Up to two per clock | A second access requires an available port, space and the right successor PC. Each block ends at its first predicted taken transfer. Four conditional/indirect/direct grants in aggregate do not imply four predicted targets |
| Direction and targets | Several predictors, private details | 512 local ten-bit histories with speculative updates and 2,048 two-bit counters, 512 indirect entries, 512 validated successor entries and an eight-deep RAS per context. No neural replica |
| Issue, ROB, names and branches | Exact sizes and pipeline length undisclosed | Each context has 128 per-instruction positions for issue and ROB, 192 unified physical names including the 64 initial mappings, per-slot branch map/stack checkpoints, 64 load credits and 32 SQ entries. Only execution resources migrate dynamically |
| Integer groups | Eight basic, two complex paths, four branch grants | Eight integer units, four branch grants, four product starts including up to two iterative divides. Shares eight grants across all classes. Division consumes a complex reservation |
| Data | Four loads and two stores with address/data work | Four read and two store opportunities. One store ticket may collect its operands on separate grants. A bank conflict, unknown older address, partial alias, coherence event or backpressure can force a wait or retry |
| Floating point | Six shared scalar and vector pipes including two divide/sqrt paths | Six scalar S/D arithmetic pipes, each using a seven-stage tagged FMA path. Divide/sqrt uses a serialized assist. No half precision, RVV or shared vector issue in these controls |
| Prediction of data | Store naming, stable values, move and value optimization | Optional per-context name/value conjectures, verified at retirement. No general move elimination in this generator |
| Threads | Spatial sharing with five counted dispatches per thread when both active | Two windows compete for eight shared grants. One requester can take all eight. Crest Twin is a separate fixed 4+4 teaching control |
| Fast address space | 48-bit published PA/VA | Bare RAM only under a uniform permission grant. Privileged accesses, MMIO, atomics and Sv39 translation go through the precise path. The prior Linux boot cannot demonstrate wide translated execution |

The [dispatch table on pp. 82–83](https://docs.nvidia.com/olympus-cpu-core-software-optimization-guide-dp12531-001v0-7.pdf#page=82)
applies limits simultaneously in age order. Per thread with one/two
threads active the total counted MOp budget is 10/5. M or M0 permits 6/3,
M0 alone 3/3, changing conditional branches 3/3, L or SA 8/4, SA 4/2 and
the vector class 6/5. Its subsets V0123 or V03 or V12 or V0 allow 4/4,
V03 or V0 allow 4/2, V12 4/2, V45 2/2 and V0 2/2. The first-row count
exempts D, the I part of branch-and-link, designated load address updates
paired with L, and V0123 transfers paired with SA in one instruction.
Dispatch capacity is not the sum of these limits. RISC-V JALR computes a
target and link as one issue here. A store can have several grants and
one retirement. A fused floating multiply-add is one ISA instruction.
Moving part of an operation across a register does not by itself create
an independently scheduled micro-operation.

## Test the resource, then the recurrence

Run rates.py --pooled as in the Relay8 instructions. These are direct-RAM
retirement spacings for specific operands, 64 independent groups followed
by 64 dependent operations, checked against Spike. Each parallel group
occupies eight words with non-counted padding where needed. The single
assisted operation experiments use no padding. A retirement gap of zero
means two adjacent instructions retired together.

| Operation | Independent useful operations per clock | Gaps between 64 dependent retirements |
| --- | ---: | --- |
| ADD | 8 | 32 of zero and 31 of one |
| MUL, MULH, MULHSU, MULHU, MULW | 4 | 63 of five |
| DIV, REM and unsigned counterparts | 2/65 | 63 of 65 |
| Word divide/remainder | 2/33 | 63 of 33 |
| FADD, FSUB, FMUL and four FMA forms, S/D | 6 | 63 of eight |
| FDIV, FSQRT S | 1/33 | 63 of 33 |
| FDIV, FSQRT D | 1/62 | 63 of 62 |

The [published arithmetic table, §3.9](https://docs.nvidia.com/olympus-cpu-core-software-optimization-guide-dp12531-001v0-7.pdf#page=19)
gives six starts per clock for add/sub, multiply and fused accumulation,
with dependent latencies of two, three and four clocks respectively.
Some accumulator uses forward in two. Scalar H/S/D divide and square
root share two starts per clock with latencies 6/8/13. For 128-bit
D/S/H vector forms the latency and rate pairs are 14 and 1, 11 and
1/2, 13 and 1/4. A standard-vector implementation must share the physical
arithmetic resources, preserve separate architectural register names,
flags, rounding and precise exceptions, and measure mixed contention.
The observed eight-clock FP gaps include scheduling and retirement.
They cannot be compared as pure execution latency.

## Code to inspect

Under src/main/scala/scabook/riscv check Config.scala, PackedSupply.scala,
PackedWindow.scala, Confluence.scala, Relay.scala, FmaPipe.scala,
Floating.scala, Terrace.scala, TerraceMmu.scala and Hart.scala. With
the default Terrace policy, eight 64-byte-line banks with two lookup
ports and three miss records each back 64 KiB four-way instruction,
96 KiB six-way data, 2 MiB eight-way private L2 and 2 MiB per physical
core of shared last-level capacity. Instruction lines are clean. Dirty
data move through a victim hierarchy. The teaching last level scales
with physical cores, not SMT contexts. It is not a simulation of the
164 MiB socket. The 64 and 112 fully associative first-level translation
buffers and six-way 3,072-entry second level admit four requests in
the separate walker test. The integrated precise hart uses one. The
line size, bank mapping, replacement, prefetch policy, candidate histories,
checking and service delays here are experimental choices.
