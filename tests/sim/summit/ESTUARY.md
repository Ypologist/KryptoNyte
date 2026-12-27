# Estuary10 and the third FMA operand

Build on [Inlet10](INLET.md). Keep the multiplier and the fused result's
single rounding. The product can start from A and B before C is ready.
An FMA using a previous result as a factor cannot use this shortcut.

* PackedWindow.scala tracks selected fixed-latency FMUL and FMA
  destinations by physical name. Delay their eligibility by two edges
  and clear both stages on a context kill. With SUMMIT_LATE=1 a
  qualifying third source can pass selection before the value is ready.
* Confluence.scala passes the issuing hart and slot to the delayed read.
  Check ownership, liveness and readiness before using the full addend.
  Suppress the read on a current or recent squash. The two harts
  keep separate values even when their local indices coincide.
* Shoal.scala registers the significand product separately. Inlet.scala
  aligns the scalar or vector elements with the delayed addend. Both
  settings on Estuary use this datapath. The switch controls admission.
  It does not change a factor dependence or add a second rounding.

## Reproduce

Use the [normal prerequisites](README.md), the assembler and reference
described in INLET.md and a fresh OUT directory.

~~~sh
set -e
v=tests/sim/summit
JOBS=1 bash "$v/build-terrace.sh" estuary10 terrace-metered
s=rtl/SummitNyte/rv64gc/build/estuary10/terrace-metered/VConfluence
python3 -B "$v/estuary.py" "$s" "$OUT/acc"
for w in 0 5; do
    SUMMIT_LATE=1 python3 -B "$v/peer_fp.py" "$s" "$OUT/late-$w" --wait "$w" --late
done
for m in 0 1; do
    SUMMIT_LATE=$m python3 -B "$v/inlet.py" "$s" "$OUT/vector-$m"
done
python3 -B "$v/atlas.py" "$s" "$OUT/atlas"
python3 -B "$v/atlas_interrupt.py" "$s" "$OUT/prefix"
~~~

## Matched observations

The scalar guest retires 534 instructions. The expanded rate guest adds
24 independent vector accumulators, so compare it to itself at mode zero.
Do not use the earlier 1,538-instruction Inlet rate image as its control.
Both settings in each row agree with Spike and with one another.

| Guest | Retired | Memory | Off clocks | On clocks |
| --- | ---: | --- | ---: | ---: |
| Scalar | 534 | Direct | 2,367 | 2,003 |
| Scalar | 534 | Cached | 4,014 | 3,712 |
| Vector | 1,780 | Direct | 3,438 | 3,254 |
| Vector | 1,780 | Cached | 7,854 | 7,772 |

On direct memory all 63 consecutive accumulator retirement gaps in each
precision changed from four clocks to two. The factor chains stayed at
four. For FMUL followed by FMA, the observed gap changed from four to
three. The producer takes three clocks to the consumer's four. This is
a retirement interval. On cached memory one of the 63 accelerated scalar
single-precision gaps was 36 clocks. Keep that observation.

On both precisions 96 vector FMAs rotating across six destinations took
61 clocks without early selection and 31 with it. With 24 destinations
the same number took 16 clocks either way. These are inclusive spans.
A vector double divide or square root has a dependent gap of 14 and an
independent gap of one. For single precision the corresponding gaps are
11 and two, since the two long-operation resources serve four elements.
Scalar half precision and 128-bit half vectors are outside this experiment.
All rates here are cycle measurements, with no post-layout timing claim.
