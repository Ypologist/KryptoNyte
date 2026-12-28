# Fjord10 and scalar floating-point memory traffic

[Harbor10](HARBOR.md) issues scalar and packed arithmetic on the same
six positions. A scalar floating-point memory instruction still took
the serial path. Fjord10 enables `fpTransfers` in the same ten-wide
configuration. There are still four read and two write opportunities
in total. Integer and scalar floating-point traffic compete for them.

## Follow an operand

In `rtl/SummitNyte/rv64gc/src/main/scala/scabook/riscv` see
`Config.scala` and `Fjord.scala` for selection and transfer format.
`Reach.scala` checks the floating-point status before admitting an
instruction. `Front.scala` and `PackedSupply.scala` keep compressed
expansion, integer base and floating-point data distinct. FLH, FLW and
FLD write a floating-point name. In contrast with x0, f0 is writable.
FSH, FSW and FSD read that name and write only the addressed bytes.
An instruction in the vector memory encoding space can share the
major opcode. Check its width before choosing this scalar path.

`PackedWindow.scala` uses the same result formatting on speculative
reads, forwarded bytes, memory-name predictions and the retiring
reread. Set unused high bits to ones for a half or a word. Preserve
raw NaN payloads. No arithmetic rounding or new exception flags belong
to the transfer. `Relay.scala` also allows a load into f0. The old
age checks, translation checks, store order and precise fallback
remain in force. An operation that must retry in the serial path
can still retire once with its original PC and instruction.

## Reproduce the checks

Use the [repository setup](README.md), Spike with the required
instruction extensions, GNU RISC-V tools, sbt and Verilator. From a
clean shell at the repository root run

~~~bash
set -eu
v=tests/sim/summit
b=rtl/SummitNyte/rv64gc/build
out=$(mktemp -d)
for model in harbor10 fjord10
do
    JOBS=1 bash "$v/build-terrace.sh" "$model" terrace-metered
done
export SUMMIT_GROVE=1 SUMMIT_FOLD=3 SUMMIT_WEAVE=1 SUMMIT_LATE=1
export SUMMIT_AHEAD=0 SUMMIT_RELAY=0 SUMMIT_TIDE=0 SUMMIT_BROOK=0
a="$b/harbor10/terrace-metered/VConfluence"
s="$b/fjord10/terrace-metered/VConfluence"
for t in fjord fjord_fault fjord_ports
do
    python3 -B "$v/$t.py" "$a" "$out/$t-before" --control
    python3 -B "$v/$t.py" "$s" "$out/$t-after"
done
python3 -B "$v/fjord_ports.py" "$s" "$out/fjord_ports-after" --check
python3 -B "$v/fjord_alias.py" "$s" "$out/alias"
~~~

`fjord.py` checks 175 instructions against Spike on each memory path,
including compressed transfers, distinct f0 and x0, raw data and a
wrong-path marker. An initial test used FMV.X.H outside the implemented
subset. It trapped on the control. The corrected test reads all 64
boxed bits through FMV.X.D. Both runs of the new path counted 14 loads,
8 stores and 9 forwarding events. Those events are observed at issue
and can include work that is later squashed.

`fjord_fault.py` checks disabled status, misalignment, store ordering,
a device write and a translated remap. Direct and cached runs matched
115 and 1,346 retirements respectively for the two programs in each
mode. The first program takes causes 2, 2, 4 and 6. The second takes
a store page fault at 0x40000008. Trap identities come from the PC,
cause and available fault address. The aggregate retry count cannot
identify individual exceptions.

`fjord_alias.py` checks 793 retirements per word or byte case. With
ordered execution the word case recorded 64 forwards and the byte
case 32. Neither replayed. With aggressive load speculation each case
recorded 33 floating-point replays and 31 main-window loads. All
64 architectural loads remain in each reference stream. A forwarding
count and a successful retirement count refer to different events.
Separate trials exercise memory renaming and a delayed reread.

## Simultaneous transfers

The test executes 96 groups per hart, four FLDs and two FSDs per
group, with disjoint pages for the two harts. It compares the 625
payload instructions per hart to independent Spike intervals and
checks final data. Whole clocks include startup and synchronization.
A repeated request contributes another offer on each waiting edge.
The final three columns describe Fjord10. Harbor10 never accepted
all six in a single clock in these runs.

| Harts | Path | Harbor clocks | Fjord clocks | 4+2 offers | 4+2 accepted | Longest streak |
|---:|---|---:|---:|---:|---:|---:|
| 1 | Direct | 3,551 | 167 | 95 | 95 | 95 |
| 1 | Cached | 4,279 | 597 | 93 | 71 | 64 |
| 1 | Delayed | 12,999 | 1,588 | 400 | 0 | 0 |
| 2 | Direct | 3,565 | 276 | 189 | 189 | 188 |
| 2 | Cached | 4,815 | 932 | 202 | 123 | 118 |
| 2 | Delayed | 14,496 | 2,035 | 1,128 | 0 | 0 |

These selected standard encodings and probes do not establish full
Zfh, V, platform or memory-model compliance. The numbers describe
RTL clocks. They do not measure frequency or physical implementation.

## Which programs had work for the new path?

An instruction scan through the success store on each of the 22 RV64
reference streams found 175,007 scalar floating-point transfers across
five programs. The table uses the same whole guest and corresponding
Spike reference on both machines with cold caches. FIR and the one-pass
CoreMark are controls with zero such transfers.

| Image | Retired | Harbor10 clocks | Fjord10 clocks |
|---|---:|---:|---:|
| st | 88,276 | 249,189 | 136,452 |
| nbody | 117,044 | 339,547 | 34,263 |
| minver | 922,266 | 1,322,561 | 552,237 |
| wikisort | 1,510,782 | 456,866 | 388,863 |
| cubic | 4,509,953 | 1,362,339 | 1,194,270 |
| fir | 36,696 | 17,216 | 17,216 |
| coremark | 405,020 | 85,375 | 85,375 |

The count for each program includes setup and output checks. The same
input and output do not imply the same issue traffic. An instruction
can issue speculatively, be cancelled and appear again. Use the matched
retired stream when comparing architectural work.
