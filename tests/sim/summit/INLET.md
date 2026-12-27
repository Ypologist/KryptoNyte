# Inlet10 and a shared 128-bit execution group

Inlet10 extends [Shoal10](SHOAL.md). Keep scalar RV64GC available.
The additional teaching configuration recognizes selected standard
vector encodings. It does not advertise a complete V extension.

Each hart has 32 architectural vector registers of 128 bits. The
integer, floating-point and vector maps name independent register
spaces. A speculative instruction has a destination tag and hart
identity. Tail preservation and accumulation need the previous
destination value. Six arithmetic positions serve both scalar and
vector work. Inlet uses the low element of a position for standalone
scalar work. The upper elements extend a position for four binary32
or two binary64 elements. Two shared long-operation resources service
divide and square root. A vector double group needs both together.
A single group of four binary32 elements uses them over two launches.

## Implemented slice

* Standard length setup, LMUL 1 and element widths 32 and 64. The
  guests use unmasked operations, including zero and shortened lengths.
  Inactive tails are preserved. Vector status must be enabled, with
  floating-point status also enabled for FP operations.
* Integer vector-vector add, subtract, AND, OR and XOR. FP vector-vector
  add, subtract, multiply, divide and accumulate, plus square root.
  See [Inlet.scala](../../../rtl/SummitNyte/rv64gc/src/main/scala/scabook/riscv/Inlet.scala)
  for exact operation, rounding and masking checks.
* Aligned unit-stride loads and stores at matching element width use
  the precise element path through the hart's permission and address
  checks. A successful element advances the restart index. A fault
  retains the failing index. The final element completes the instruction.
  Unmasked arithmetic and memory restart have different test coverage.
* No general masks, segmented or indexed memory, arbitrary vector
  register grouping, chaining, full vector ABI or vector Linux claim.

## Reproduce

Use the [Summit tools](README.md), Clang with the standard V assembler
and a Spike with RV64GCV. Start with a fresh OUT directory.

~~~sh
set -e
v=tests/sim/summit
JOBS=1 bash "$v/build-terrace.sh" inlet10 terrace-metered
s=rtl/SummitNyte/rv64gc/build/inlet10/terrace-metered/VConfluence
python3 -B "$v/inlet.py" "$s" "$OUT/vector"
for w in 0 5; do
    python3 -B "$v/peer_fp.py" "$s" "$OUT/peer-$w" --wait "$w"
    python3 -B "$v/precise_fp.py" "$s" "$OUT/squash-$w" --wait "$w"
done
python3 -B "$v/atlas.py" "$s" "$OUT/atlas"
python3 -B "$v/atlas_interrupt.py" "$s" "$OUT/prefix"
~~~

Each row matched the reference in both direct and cached runs.
Full vector writes include every bit of the 128-bit destination.
The arithmetic stream reaches six simultaneous grants. The whole
rate guest has 33 mixed scalar/vector grant edges on direct RAM and
37 on cached memory. The mixed count is not a per-clock throughput.

| Program | Retired | Vector results |
| --- | ---: | ---: |
| inlet | 776 | 44 |
| inlet-rates | 1,538 | 1,386 |
| inlet-restart | 115 | 2 |
| inlet-disabled | 67 | 2 |

The restart guest denies element two of a load and of a store.
On direct RAM it takes causes 5 and 7 at clocks 66 and 122.
The trap handler changes the already completed prefix. Restarting
the transfer at element zero would corrupt the result. The retried
load completes at PC 0x8000006c with elements 1, 2, 3 and 4.
An early trial forgot a decoder credit on a restarted operation.
The measured version charges that credit before dispatch. The
disabled-state probe includes unsupported encodings and four
illegal instructions. The bounded tests do not certify all RVV.
