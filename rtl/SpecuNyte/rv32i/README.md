# SpecuNyte RV32I

This single-thread core can dispatch, issue and retire two instructions per
cycle. It shares the book decoder, immediate generator, integer ALU and
[DuoIssueNyte](../../DuoIssueNyte/rv32i/README.md) RV32I checks and ports.
The [first ReorderNyte](../../ReorderNyte/rv32i/README.md) stops dispatch at
control transfers. Here the front end predicts a path and continues renaming.

See the [issue and recovery experiments](CONTROLS.md) for separate
controls that let both ports select from either bank and redirect a
misprediction during execute. The following describes the default build.

## Following a packet

1. Fetch two consecutive instruction words. Predict JAL taken, JALR sequential
   and conditional branches with 64 two-bit saturating counters indexed by
   PC bits 7 through 2. They start weakly not taken and train only at commit.
   A predicted transfer ends the packet at that lane.
2. Decode RV32I, mark source fields and retain any instruction fault.
3. Rename by reading a speculative map and picking distinct names from a
   bitmap free list. Bypass earlier mappings to younger lanes, including the
   previous destination for WAW. The allocator conservatively requires two
   free names for a nonempty packet even if only one lane needs a name.
4. Dispatch one row into an eight-row, 16-entry ROB. A shorter packet
   leaves holes. The issue queues and load/store queue share the row
   indices. Each memory operation remembers its closest older store.
5. Select the oldest ready operation in each bank relative to the circular
   head. There is one bank per lane. An idle bank cannot take a second
   operation from a busy bank.
6. Read operands from the 48-entry physical register file. Physical zero
   stays zero. Readers keep their names across younger overwrites.
7. Execute on two independent integer units, including address generation
   and branch resolution. Exceptions travel with their instructions.
8. Write back results and clear busy bits. Consumers can issue the following
   cycle. A load address alone never makes its destination ready.

**Commit** independently retires a contiguous prefix of one row. It updates
the committed map and frees the previous names. A partially retired row
keeps its place. At a prediction miss the core redirects at commit, restores
the map and free list *including* that prefix, and kills all younger work.
A synchronous fault suppresses the faulting instruction and reports PC,
cause and trap value, then halts until reset. There is no trap handler.

## Ordered scratchpad

Only the oldest eligible memory operation can drive the external port.
A request remains stable until ready. Stores take effect only with valid,
ready and no error. A load may already have obtained all its bytes from
the closest older store holding the port or completing concurrently in
the same row. Forwarding requires identical start addresses and sufficient
store width. The load performs its own sign or zero extension. Otherwise
the load reads the port at commit. Even a forwarded load uses the row's
single memory retirement slot. A failed store squashes all its consumers.

This assumes one private, uniform, readable and writable scratchpad with
no outside writers, devices or read side effects. Instruction fetch is
side-effect-free. There is no cache, coherence, self-modifying code support,
privileged ISA, interrupt delivery, M extension or RISC-V certification.
The ELF environment traps misaligned accesses. The separate Chapter 19
byte-window configuration permits them, matching the in-order experiments.

## Trace with delayed memory

In the directed speculation ELF, values below are hexadecimal PC offsets
from 0x80000000. The bypass lets the branch using the load result issue
while the older store still waits. Only the store touches the data port.

| Cycle | Issue bank 0 | Issue bank 1 | Port | Retire |
|---:|---|---|---|---|
| 13 | 10 SW | 14 LW | idle | 04 |
| 17 | 18 BNE | — | wait | — |
| 18 | 40 | — | wait | — |
| 23 | — | 4c | store accepted | 10 |
| 24 | — | — | idle | 14 forwarded |
| 25 | — | — | idle | 18, 1c |

## Reproduce

Use the same [tools and source images](../../DuoIssueNyte/rv32i/STUDY.md).
From the repository root run the following. The first command includes
sbt clean test, generation through the conformance script, Verilator lint,
four directed ELFs and all 40 selected architectural ELFs both with and
without variable response delays. The remaining commands require the
completed width-study manifest and streams, BOOK and the Nangate45 typical
LIBERTY file.

```sh
tests/sim/check_window.sh specu
python3 tests/sim/issue_study/window.py specu
tests/sim/issue_study/map_window.sh specu
python3 tests/sim/issue_study/report_window.py specu
```

See target/speculation.6.exec here for grants and retirement, and
tests/sim/build/study for specu.json and synth-specu. The report shows
per-image cycles and complete architectural retirement digests. The
bypass counter counts cycles with a grant skipping an older pending
operation in that bank. Contention means multiple ready operations in a
bank. Pressure counters can overlap. Recovery counts empty retirement
cycles from a redirect to the next commit, excluding both endpoints.

## Results for the 16-entry design

All 22 image hashes, final results, retirement counts and seven-word
retirement streams matched the width study. The full run retired
236,802,283 instructions in 412,683,230 cycles. Giving each image equal
weight yields geometric mean IPC 0.5951 and CPI 1.6803. ReorderNyte reached
0.7858 IPC. The longer dependence latency and commit-time redirects matter
even with a wider front end. There were 15,053,569 redirects and eight
empty retirement cycles per recovery. The ROB blocked dispatch in 31.75%
of cycles, banks had contention in 22.27%, and a second memory operation
blocked retirement in 0.92%. There were 6,602 forwarded loads.

The same core-only Yosys/ABC and OpenSTA experiment used 59,491 cells
and 108,022 µm². A 2.9591 ns mapped setup path implies 337.94 MHz and
201.12 million instructions/s at the geometric mean IPC. These are
pre-layout estimates with register-based arrays, typical cells, ideal
clock, zero input/output delays, 0.05 ns input transition and 5 fF output
loads. External memory, clock distribution and routed wires are excluded.
Four unused high output bits are constant zero and checked in the netlist.
