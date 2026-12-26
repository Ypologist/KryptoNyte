# From DeepNyte to SummitNyte

Start with the four-wide RV32I + Zmmul
[Span64, Braid64 and Knot64 source](https://github.com/Ypologist/KryptoNyte/blob/d680bb014decb39521ea4754bddedd958003ca0e/rtl/DeepNyte/rv32i/src/main/scala/scabook/riscv/PackedDeep.scala)
(D in the table), its `GenerateDeep.scala` presets and the same project's
`src/test/scala/scabook/riscv/PackedPrecisionSpec.scala`. The ticket comparator is in rtl/SpecuNyte/rv32i/src/main/scala/scabook/riscv/RiscvSpeculative.scala 117–241. Select span64, braid64 or knot64 through bash tests/sim/check_window.sh. Earlier generations and failed alternatives retain their exact public revisions in Chapter 19's packed64 manifest and the recovery, memory, multiplier and timing studies. Span64 is the pre-study IPC reference.

RV64 locators use the [shared-capable RTL](https://github.com/Ypologist/KryptoNyte/tree/595c348d87998f4b11caeb9359a26873714f8be6/rtl/SummitNyte/rv64gc/src/main/scala/scabook/riscv). W means PackedWindow.scala and F means PackedSupply.scala. All test filenames below are relative to tests/sim/summit. [Run the gates](../../../tests/sim/summit/CREST.md) for the chosen setting. This is a new implementation behind SummitSystem and SummitHart's existing ownership boundary. It has no Window row issue queues.

| Optimisation and RV32 source | RV64 implementation | Acceptance evidence to retain |
|---|---|---|
| Ribbon per-instruction head, tail, free ring, names. D 99–161, 330–399, 866–915 | W 98–129, 470–564. x0 is pinned, f0 is writable. Ordered intra-packet rename and a consumed name for every slot. The old 16-name recycler isolates bank writeback, here the ring returns the previous name at commit, with no extra recycle queue or same-edge reuse. 64 architectural names plus a full window. Destination-less instructions return their temporary name | packed.py partial groups and repeated wrap, regression.py RAW/WAW, architectural signatures |
| Sustained turnover, Step continued retirement across an acknowledged store. D 837–914 | W 159–230. Prefix spans previous packets, stops at a bad slot or failed port. Two committed stores subject to distinct banks | faults.py, stress.py, packed.py, forced waits |
| Pool age-based selection, preceding wakeup and speculative read work. D 489–678, 714–821 | W 231–310. Scan all pending slots. Grant by age with FU quotas. A successful private load and integer result can wake the next edge. A rejected load stays pending. No use of unconfirmed values | recurrence.py, stress.py. Record idle slots and achieved grants |
| Span fast companion and Knot two-source dependent chaining. D 617–678, 724–753 | W 254–300. Keep all normal grants. Spare upper-half ports may consume lower-half integer results through both matching source tags. Two architectural instructions remain visible | packed.py, recurrence.py, exact reference event streams |
| Four initiation-one products and Pfinish forwarding, D 782–821 and earlier Flow study | W 402–469 and Integer.scala 66–148. Two M/D inputs plus two product-only paths, 4 registered product cuts, six F/D FMA paths at width eight. Only the two M/D lanes divide | stress.py, fma.sh, recurrence.py, ACT3 M/F/D |
| Paced, Ptwin, Weft, Dash, Flight. D 154–165, 433–502, 917–1038 | W 24–51 and 311–402. Age-bounded tickets, independent address/data halves, subword forwarding from youngest overlapping older store. Unknown or incomplete coverage waits. Two/four successful read ports, commit-only stores. Successful local DRAM response can wake at next issue, no late revoke needed on this handshake | packed.py faults, overlaps and waits, protection.sh, faults.py, stress.py |
| Tag, RAS8, Harp speculative history. D 168–246, 303–320 | F 9–33, 69–108. x1/x5, compressed fall-through, speculative/committed stack, 512 local histories of 10 bits, 4 counters per row, tagged indirect targets. Direction trains at retirement and discards tentative history at correction | nested calls and redirects, targets, full Spike |
| Turn fall-through and Braid second packet. D 197–305, 329–398 | F 109–202. Independent instruction reads, byte length expansion, confirm successor before enqueue, reject wrong target or invalid aperture. Head may combine queued words with new suffix | compressed ACT3, tagged stale target counts, right-path event comparison |
| Pivot checkpoint, ahead recovery and precise retirement. D 397–431, 765–781, 822–915 | W 159–230, 289–309, 487–558. Oldest miss wins. Restore rename, free and SQ tails, RAS and next PC. Cancel slow pipelines and requeue older work. Hart.scala 183–213 owns PMP, Sv39 handoff, interrupts, MMIO, CSRs, A and precise stepping | denied accesses, trap PC/cause/address, branch redirect across older operations, protected Linux control and shared-cache validation |
| Optional fusion controls, Quay and its timing-only predecessors | No custom opcode or fabricated instruction credits. Knot chaining is forwarding. Earlier compound multiply-add losses are specific to their window and workload. Preserve negative/timing-only variants in Chapter 19 | No change to instruction counts for a fixed image |

The historical Paired engine (9bf31ad, Window.scala 101–166, 204–269, 339–486) has eight-wide intake and commit, up to forty rows of eight, sixteen entries per FIFO lane, and only lane heads contend. Physical result names are row/lane versions with a committed-register fallback. The nominal prf=416 parameter caps rows, it does not supply 416 arbitrary wakeup names. Loads are consumed at the oldest row. Paired can continue one slot-zero prediction in the same fetch bytes. It has a 256-entry direction table and tagged indirect targets. It does not have the new return stack or execute-time checkpoint repair.

| Single-hart setting | Paired | Crest4 | Crest8 |
|---|---:|---:|---:|
| Fetch bytes available / independent addresses | 32 / 1 | 16 / 2 | 32 / 2 |
| Maximum predecoded positions / rename / dispatch / issue / retire | 8/8/8/8/8 | 8/4/4/4/4 | 16/8/8/8/8 |
| ROB instructions / issue capacity | 320 row slots / 128 FIFO | 64 / 64 | 128 / 128 |
| Shared physical integer and floating names | row values + 64 committed | 128 | 192 |
| Checkpoint limit | 16 controls | 64 | 128 |
| Load quota / store entries | 96 combined | 32 / 16 | 64 / 32 |
| Integer lanes / branches / M-D ports / extra MUL | 8/4/2/0 | 4/4/2/2 | 8/4/2/2 |
| Load / committed store / fast FP caps | 4/2/6 | 2/2/3 | 4/2/6 |

Issue and retire limits span all classes. A fused FMA is one ISA instruction. The fast arithmetic subset uses the existing HardFloat paths, with other operations stepping precisely. Direct RAM has eight address banks with two allowed reads or exclusive store access per bank on Crest. Private early forwarding bypasses the array. No claim of four L1 hits from backing storage, no Linux speed claim for the direct path. Growth from four to eight changes support resources too. Cite actual elaboration, not a list of possible parameters.

### Which resources actually scale?

`Summit.packed(w,n,stores)` links the per-hart physical file to the
window. Demand one name per instruction, including a temporary for a store.
A larger window therefore needs a longer free ring. The IQ is a pending
mask over the same positions. Every slot can hold a post-instruction map
and stack recovery point. Capacity settings for the earlier row engine do
not create extra schedulers or additional free names here. The elaborator
requires either four or eight dispatch lanes per context. Narrower decode,
rename, issue and commit caps can restrict the group. Fetch bandwidth is
one block of four bytes per lane and, optionally, a second block. A pair
of compressed instructions still consumes two instruction credits.
`Packing.second`, `chain`, `fallThrough` and `products` are elaboration
choices. The large combinational select and map writes have no timing
qualification in this experiment.

The eight-wide setting permits integer arithmetic on every lane. A
multiply, divide, branch, load or FP operation also consumes an eligible
issue slot. Dedicated resources cap the subset that can issue. Dividers
can be busy for many cycles. One consumer can use a result from the first
half of the grants on the same edge only when its own upper-half slot is
free. A second consumer cannot extend that into a third link. A mispredict
redirects from the oldest offending instruction and restarts older
unfinished long operations if necessary. The serial owner retains the
committed state through all squashes.

### Ordinary RAM versus the system

* The fast path requires bare execution in the aligned 256 MiB RAM
  aperture, a uniform protection grant, no MPRV override and no live
  LR reservation. The test platform's one HTIF doubleword is excluded.
  The external contract permits early reads of ordinary RAM only.
  Platform integrations with other devices in this aperture must exclude
  those regions first.
* A failed or unsupported instruction returns to the precise hart.
  The hart executes the instruction at the architectural PC and owns
  traps, translation, privilege changes, A, device accesses and unsupported
  FP fast paths. An interrupt can discard work after the committed prefix.
  A rejected early request cannot produce a usable value. Stores have no
  external effect until the prefix reaches them.
* `crest-twin` statically splits the eight slots into two four-wide
  contexts, each with 64 instruction positions, 128 integer/FP names,
  32 load credits, 16 stores, two load paths, one store, two products,
  one divider, two branches and three FP paths. Each context can issue on
  an edge where its neighbor also issues. A lone context cannot borrow
  the other half. Predictor, map, stack and checkpoints are private.
  The shared eight banks rotate priority. A secondary read is hit-only.
  Every load, including a forwarded load, must revalidate in the retirement
  prefix. A changed value forces precise re-execution before younger
  stores can write. These rereads use real load bandwidth. The second
  predicted instruction block can only reuse bytes from the same cached
  fetch response. There is one instruction refill interface per context.
* An instruction read, a backing access, a speculative probe, a successful
  forwarded load and an architectural retirement are different events.
  Compare exact clock counts only with like inputs and memory models.
  The direct-memory entry point disables speculative acceleration on boot.
  The protected Linux test exercises the shared architectural control.
  Passing that test does not measure translated eight-wide throughput.
