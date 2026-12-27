# Shoal10 scalar floating-point issue

Shoal10 keeps the [Atlas10](ATLAS.md) access checks. Two harts share
six issue positions for scalar floating-point arithmetic. Two of the
six can start divide or square root. A pending double divide consumes
one of those start positions on its launch edge. It has a later result
date than a multiply. Before granting an operation on a pipe the
scheduler checks its future completion slot. Two different classes
could otherwise finish together on the same output.

[Shoal.scala](../../../rtl/SummitNyte/rv64gc/src/main/scala/scabook/riscv/Shoal.scala)
uses the recoding, arithmetic and rounding primitives of
[Berkeley HardFloat](https://github.com/ucb-bar/berkeley-hardfloat/tree/269c45fb57d39e6f9ffa9470b649a4cab978736e).
See prepare.py for source and license handling. Keep the rounding
mode, owning hart, destination and exception status with the result.
Only a surviving retirement updates architectural flags. The
architectural operation is scalar S or D. A later design shares
these positions with packed elements.

## Reproduce

From the repository root use a new OUT directory and the [normal
tools](README.md). Leave simulator overrides unset.

~~~sh
set -e
v=tests/sim/summit
JOBS=1 bash "$v/check-shoal.sh"
JOBS=1 bash "$v/build-terrace.sh" shoal10 terrace-metered
s=rtl/SummitNyte/rv64gc/build/shoal10/terrace-metered/VConfluence
python3 -B "$v/rates.py" "$OUT/rates" "$s" --shoal
for w in 0 5; do
    python3 -B "$v/peer_fp.py" "$s" "$OUT/peer-$w" --wait "$w"
    python3 -B "$v/precise_fp.py" "$s" "$OUT/squash-$w" --wait "$w"
done
python3 -B "$v/atlas.py" "$s" "$OUT/atlas"
python3 -B "$v/atlas_interrupt.py" "$s" "$OUT/prefix"
~~~

## Measurement boundary

The throughput probe compares the timestamps of the first retirements
of 64 independent operation groups. It also checks every member.
A separate 64-operation dependency chain gives 63 retirement gaps.
The whole program also contains initialization and checks. The numbers
below apply to the steady portions of the direct-memory probe.

| Scalar operation | Independent instructions/clock | Dependent gap, clocks |
| --- | ---: | ---: |
| S or D add/subtract | 6 | 2 |
| S or D multiply | 6 | 3 |
| S or D fused multiply-add family | 6 | 4 |
| S divide or square root | 2 | 8 |
| D divide or square root | 2 | 13 |

These are separate streams. Two roots and two divides cannot all start
on one edge. Each row reports architectural retirement intervals.
The [Olympus guide](https://docs.nvidia.com/olympus-cpu-core-software-optimization-guide-dp12531-001v0-7.pdf)
section 3.9 supplies the design targets. This experiment makes no
claim about achievable physical frequency or the vendor implementation.

## Additional checks

The standalone element compared 12,810 responses including flags to
Spike. A second pass accepted 12,697, checked 12,294 and canceled 403.
The two-hart probe checked 1,269 and 1,266 per-hart events up to the
publication barrier at each memory setting. It exercises independent
rounding and sticky flags, mixed-latency operations and name reuse.

The precise redirect probe keeps an older inexact add, delays its
branch with integer division, and places invalid and divide-by-zero
candidates plus unrelated FMAs on the path to be discarded. The
control replaces only those instructions with same-size NOPs.
After a 32-add chain both surviving FP values and NX must agree.
Both variants match 74 architectural events per hart before the
barrier with and without waits. The burst sees three six-wide FP
grant cycles versus zero in the control. This distinguishes actual
speculation from a completely idle wrong path. The histogram cannot
identify which individual divide started.
