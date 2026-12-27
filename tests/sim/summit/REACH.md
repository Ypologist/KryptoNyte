# Reach8 and Reach10

Start at [Grove8](GROVE.md). Keep both harts, their independent histories,
the shared execution paths, precise fallback, 128 live instructions per
hart, 192 physical names per hart including the 64 architectural names,
64 load credits, 32 store entries per hart and the same write-back cache.
Change the instruction stream supply first. Reach8 retains eight slots.
Reach10 then increases full decode, rename, allocation, issue and
retirement together from eight to ten. Their difference measures that
set of width changes. The number of basic integer operations that can
start remains eight. Neither setting adds fused dispatch credits.

## What the widths count

| Interface | Limit across both harts | Evidence and qualification |
| --- | --- | --- |
| Wide fetch | Two requests of 64 bytes | A single requester can claim both. An independent hart's primary takes precedence over a secondary. A cache access can wait or cross a line. |
| Instruction admission | 16 raw records | A scanner handles standard and compressed instruction lengths. Only the accepted prefix enters the queue. |
| Predicted taken | Two transfers | Traversing a second block requires its predicted start to agree with the first block's actual prediction. This is distinct from executing up to four branches. |
| Decode queue | 48 records | A shared array and two circular index lists. A simultaneous read and admission can bypass storage. The occupancy histogram counts retained entries. |
| Full decode | Eight or ten decoders | A second hart can use idle places. Two saturated harts get four or five grants each. |
| Allocation and retirement | Eight or ten slots | Per-hart prefixes preserve age and fault boundaries. Under contention they share grants. |
| Issue | Eight or ten grants | Slots above seven cannot select a basic integer operation. They can select a branch, a memory, a complex integer or an FP operation subject to class limits. |
| Speculative memory | Four reads and two writes | Independent issue capacity. Read and write verification, bank conflicts, queue credits and memory backpressure still apply. |

Compare the public dimensions in [the implementation audit](../../../rtl/SummitNyte/rv64gc/OLYMPUS.md).
This experiment measures a particular RISC-V implementation. An intake
transaction, an architectural instruction, a counted dispatch operation
and a physical memory access are different things. The measured byte
counter sums only completed wide transactions. It includes bytes discarded
after a taken branch. It excludes the serial controller's memory interface.

[Reach.scala](../../../rtl/SummitNyte/rv64gc/src/main/scala/scabook/riscv/Reach.scala)
predecodes the control subset needed for steering and checks it against
the full decode at the queue head. A rotating preference splits admission
credits. The first hart obtains free cells from one end of the bitmap
and the other from the opposite end. Assertions exclude common ownership,
track popcounts and cover the non-power-of-two wrap. A flush cancels
only that hart's membership. The next claimant cannot allocate a cell
just freed on this edge. This conservative rule can leave the decoder
short of work for a cycle.

A blocked head returns to precise execution when its predecessors drain.
The unsupported instruction and its younger predictions cannot become
a second stream of committed work. The tagged direction and exception
checks from Grove still apply to all retiring slots.

## Checks from the repository root

Use the [build prerequisites](README.md) and a fresh OUT directory.

~~~sh
v=tests/sim/summit
for n in 8 10; do
    JOBS=1 bash "$v/build-terrace.sh" "reach$n" terrace
    s="rtl/SummitNyte/rv64gc/build/reach$n/terrace/VConfluence"
    python3 -B "$v/reach.py" "$s" "$OUT/reach$n" --width "$n"
    SUMMIT_RELAY=2 SUMMIT_FOLD=3 SUMMIT_GROVE=1 \
        python3 -B "$v/packed.py" --sim "$s" --out "$OUT/packed$n"
done
~~~

Each width runs six payloads both on direct RAM at zero wait and with
the cached service at wait five. Compare each hart's instruction/result
stream up to the barrier with Spike and check both published results.
The barrier can finish at different times, so its polling count is
not a performance workload. The two-hart fault case checks payloads
of 1,225 and 3,613 instructions and one precise trap on hart zero.
The memory-order check exercises 36 litmus tests at four wait bounds.
Five of 144 RTL observations changed when widening. All observations
belong to the independently enumerated allowed sets.

## When can the extra slots work?

A synthetic group combines eight basic operations and two products.
There are 320 repeated groups. The timed GU100 inputs are separate.

| Solo bandwidth probe | Clocks | Full issue clocks | Full retirement clocks | Sixteen admissions |
| --- | ---: | ---: | ---: | ---: |
| Reach8 direct | 444 | 399 | 403 | 6 |
| Reach10 direct | 363 | 312 | 321 | 7 |
| Reach8 cached wait five | 10,584 | 399 | 249 | 204 |
| Reach10 cached wait five | 10,585 | 0 | 166 | 204 |

All four jobs retired 3,257 instructions, of which 3,231 belong to the
compared payload. On the direct ten-slot job, 43,264 delivered bytes
in 363 clocks imply at least 313 dual-block responses. There are 676
responses of 64 bytes in total. At most 363 could have been first
responses. On the joint compressed jump test with one hart, both widths
recorded 245 clocks with two predicted taken transfers on direct RAM,
and 70 with the cached service. These counts include speculation.

How can Reach10 retire ten instructions in one clock when this cached
job never issued ten? Completed instructions can wait behind a stalled
older instruction. On the clock it retires, nine successors can already
be ready. The issue and retirement histograms count different events.

Using the same whole-program controls at zero wait, the 36,696-instruction
FIR took 17,395 and 16,817 clocks with local prediction, prediction of
data off and both rename shortcuts off. With TAGE-SC, both data policies
and both rename shortcuts enabled the pair took 17,106 and 16,484.
For a single cold 405,020-instruction CoreMark invocation with plain TAGE
alone the values were 93,916 and 88,320. These small programs include
initialization and exit.

## Hold direction constant and widen in two steps

The single-hart performance (P) and validation (V) images use 100 iterations,
the same terrace write-back cache, plain tagged history, and neither
load prediction nor rename shortcuts. The two widths use the same
network of execution classes. Keep the eight-slot control when attributing
a change to instruction supply alone.

| Job | Timed retirements | Grove8 | Reach8 | Reach10 | Reach10 IPC |
| --- | ---: | ---: | ---: | ---: | ---: |
| P | 34,359,338 | 6,998,028 | 7,005,788 | 6,811,430 | 5.044365 |
| V | 34,352,963 | 6,932,924 | 6,935,179 | 6,687,244 | 5.137088 |

Entries under machine names are inclusive timer clocks. All four Reach
runs matched the reference streams and CRCs 988c and 844d. The revised instruction
supply at the same width cost 7,760 and 2,255 clocks. Raising decode through retirement
together saved 194,358 and 247,935 clocks. The latter change gives no
isolated estimate of decoder speed, clock rate or elapsed time.

On P, whole-job Reach10 recorded 66,922,685 decoder presentations,
41,065,938 allocations, 39,990,816 grants and 34,373,590 retirements.
Offers can repeat and allocated work can be squashed. A full-width
allocation can be blocked with some slots left. The pressure counter
tests free window slots against the design's allocation width. It is
not a count of clocks with all 128 entries occupied.

Use the GU100 preparation in [the shared-hart lab](CONFLUENCE.md), then
run the following from the same root with the original two images.

~~~sh
v=tests/sim/summit
for n in 8 10; do
    s="rtl/SummitNyte/rv64gc/build/reach$n/terrace/VConfluence"
    for c in gzu gzu-validation; do
        TERRACE_GU=1 SUMMIT_GROVE=1 SUMMIT_RELAY=0 SUMMIT_FOLD=0 \
            python3 -B "$v/duet.py" --host-timeout 86400 --harts 1 \
            --images "$IMAGES" --case "$c" --out "$OUT/w$n-$c" --sim "$s"
    done
done
~~~

The normal builds reproduced all 24 directed trials. Both widths also
ran the packed-window, interrupt, privilege, SMP and memory-order probes.
Each width produced 144 RTL litmus observations over 36 tests and four wait
bounds. Five observations differed across widths, all within the allowed
sets. The ten-slot machine additionally ran 318 cached architecture
signature comparisons at waits zero and five with both rename shortcuts
and store naming active. This is a regression scope, not certification.
