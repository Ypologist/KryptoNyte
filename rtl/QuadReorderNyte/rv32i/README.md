# QuadReorderNyte RV32I

How much of a gain comes from four issue slots and how much from the
number of instructions in flight? The two-wide 32-entry control holds the
nominal window and register capacity constant while the issue width changes.
A second four-wide experiment doubles window capacity. This also increases
the number of physical registers and per-bank queue depth.

| Configuration | Fetch through commit width | ROB entries | Rows per bank | Physical registers | Integer units |
|---|---:|---:|---:|---:|---:|
| specu | 2 | 16 | 8 | 48 | 2 |
| pair32 | 2 | 32 | 16 | 64 | 2 |
| quad32 | 4 | 32 | 8 | 64 | 4 |
| quad64 | 4 | 64 | 16 | 96 | 4 |

The [SpecuNyte stages and contracts](../../SpecuNyte/rv32i/README.md)
are shared Chisel sources. Four-wide execution needs up to eight operand
reads and four result writes plus the ordered load port. The front end
fetches a consecutive four-word window at any aligned PC in one cycle.
An earlier predicted transfer truncates that window. Its unused slots
stay empty through retirement. A full row of independent arithmetic can
issue and retire together. Each bank selects one oldest ready instruction.
Retirement never crosses a row boundary. All four integer units can
compute addresses concurrently. Only one load or store per cycle can
retire, including a load that already obtained data by forwarding.

The 64-counter predictor, direct instruction memory, data scratchpad,
alignment modes, ALU latency, free-list policy and commit-time recovery
match across the four configurations. A wider design has fewer rows
at a fixed ROB size. The fraction of unused slots and the number of
competing ready instructions per bank can therefore change too.

## Run the comparison

Use the [Chapter 19 toolchain and validated width-study inputs](../../DuoIssueNyte/rv32i/STUDY.md).
From this project, a single generation and directed test run uses
`sbt 'runMain scabook.riscv.GenerateQuad quad32' 'testOnly *Quad32Spec'`.
From the repository root, run all gates with BOOK and LIBERTY set.

```sh
for name in specu pair32 quad32 quad64; do
  tests/sim/check_window.sh "$name"
  python3 tests/sim/issue_study/window.py "$name"
  tests/sim/issue_study/map_window.sh "$name"
  python3 tests/sim/issue_study/report_window.py "$name"
done
```

The corresponding conformance entry points take `--processor pair32`,
`--processor quad32` or `--processor quad64`. For each, check_window.sh
requires all 40 architectural ELF retirement traces and signatures against
Spike, variable-delay replay, Verilator lint and four directed ELFs at
both latencies. It requires full-width grants and commit, bank bypass,
redirects, forwarding and more allocations than physical names. Chisel
tests inject access and alignment faults, check oldest-ready ordering on
a simultaneous wakeup and exercise a lane-two misprediction that squashes
a lane-three exception after two writes to the same architectural register.

The cycle traces are in target/NAME/speculation.6.exec. Each study writes
NAME.json and synth-NAME/{map,sta}.log under tests/sim/build/study.
The report prints the SHA-256 of each complete retirement stream.
Issue, pending work and occupancy include speculative execution. IPC
uses retired work only.
