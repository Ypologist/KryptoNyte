# Retiming the RV32I datapath

## Registered DeepNyte writes

The `retimed` setting keeps four lanes, 32 ROB slots, 64 physical names, four
issue banks, a 64-counter predictor, commit-time redirection and one ordered
data port. The original `deep` generator stays available. Source
`9bb09974a650966e70515ed4d208777ad005c455` and tests
`d143ec1dfaa0aacc75e03faad9a83bc48bbb352b` use the public Chapter 19 ALU.
The control is the archived [DeepNyte](README.md) elaboration.

Three changes interrupt long dependencies.

* Capture the row-pop decision with the two completion reads. Compute local
  stop conditions in parallel. A blocked slot stops every younger slot and
  the first active memory instruction reserves the only port. Credits count
  physical names and are checked against the free bitmap. A forwarding
  candidate still needs the exact youngest preceding store tag, address and
  byte coverage. Compare possible sources in parallel with port selection.
* Wake on completion or an accepted load response. Capture one-hot enables
  and data at that edge. At the next edge the consumer enters register read
  and the physical write lands. Its operands are sampled a cycle later.
  The ALU ports and the single external load port cannot write the same
  physical name. A retiring load survives a simultaneous younger redirect.
  Commit remains independent of the delayed physical write.
* Compute the branch comparison and effective address alongside the integer
  ALU. Comparisons use the signedness in `funct3`. JALR clears bit zero.
  The fault payload and target no longer depend on the final ALU selector.

The result still takes ten stages through the completion read plus commit.
The write-port register sits on the production of physical values, outside
the grant-to-read latency. Assertions check exclusive writers, free names
and precise retirement. A dedicated test requires the first grant one
cycle after a delayed load and exercises four simultaneous consumers.

### Evidence

Use the [common ASAP7 setup](README.md). Mapped OpenSTA max periods include
clock-to-Q and setup at RVT TT, 0.70 V, 25 °C, 2 fF outputs, zero I/O
delays, 50 ps input transitions and an ideal 1,000 ps clock. Register
files and queues are flops. The scratchpad is external. Both all-path
limits equal the respective register limits. No physical closure is implied.

| Design | Cells | Flops | µm² | Register ps | MHz | Mean IPC | Suite ms |
|---|---:|---:|---:|---:|---:|---:|---:|
| DeepNyte | 262869 | 22194 | 22699.194 | 1563.9650 | 639.400 | 0.584421 | 656.970 |
| Retimed | 249615 | 22641 | 22185.657 | 1140.3964 | 876.888 | 0.584421 | 479.043 |

The worst path moved from `head[1]` to `prf_5[0]` (48 combinational cells)
to `head[0]` to `queues_3_ext.Memory[5][0]` (30). Five buffers consume
331.154 ps on the new path. The longest register paths ending in control,
rename, issue and writeback now take 1046.209, 1112.085, 1094.272 and
1133.510 ps. Register to output peaks at 1065.362 ps. The input to register
limit is 912.116 ps. Several cones exceed the 666.7 ps design goal.
The next cut would separate retirement authorization from queue insertion
and reserve a corresponding cancel token for wrong-path dispatch.

Both runs retired 236,802,283 instructions in 420,067,081 cycles. IPC is the
geometric mean across the 22 unchanged RV32I images. Time sums each image's
cycles once and multiplies by the register period. Every counter and stream
digest matched. The ROB blocked dispatch in 39.00% of cycles, 15.81% had
same-bank contention, and 15,053,569 redirects averaged ten empty commit
cycles. These events overlap. The clock improvement cannot remove those
stalls.

### Reproduce

Run from the repository root with the existing toolchain, original
`measurements.json`, `deep.json` and the complete 22-image manifest and inputs
in `tests/sim/build/study`. Set `BOOK` to the textbook Chisel project.
Use fresh scratch for synthesis. Keep the original flow variables for
the earlier designs and use `BALANCED` as in [the recovery study](BALANCE.md).

```sh
(cd rtl/DeepNyte/rv32i && sbt 'runMain scabook.riscv.GenerateDeep' test)
tests/sim/check_window.sh retimed
JOBS=6 python3 tests/sim/issue_study/window.py retimed
cmp tests/sim/build/study/{deep,retimed}.json
export RETIMED="$PWD/rtl/DeepNyte/rv32i/generated/retimed"
pd=physical_design/asap7
"$pd/map.sh" retimed RiscvSpeculative "$RETIMED"
"$pd/sta.sh" "$ASAP7_OUT/retimed"
"$pd/study.sh" check
python3 "$pd/report.py" "$ASAP7_OUT" "$ASAP7_LIB" --study tests/sim/build/study --balanced --retimed
```

The gate requires Verilator lint, 40 Spike architectural signatures and
retirement streams, all 40 with variable waits and four directed programs
at each latency setting. This is bounded RV32I evidence.
