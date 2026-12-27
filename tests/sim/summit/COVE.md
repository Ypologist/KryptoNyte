# Cove10 and shared 128-bit round operations

Keep [Delta10](DELTA.md) as the half-precision control. Cove10 adds a
selected set of standard vector AES round operations to the six shared
arithmetic positions. These are 128-bit groups with e32,m1 and four
elements. There is no new instruction encoding, key schedule or claim
of a full V or Zvkned implementation. See the
[ratified vector cryptography specification](https://docs.riscv.org/reference/isa/v20260120/unpriv/vector-crypto.html)
and the [FIPS 197 examples](https://doi.org/10.6028/NIST.FIPS.197-upd1).

The [Vera whitepaper](https://dam-cdn.nvd.orangelogic.com/AssetLink/lptf1ea6nbw67y10wro347r4a3biqt0w.pdf)
identifies two vector paths for cryptography. The
[optimization guide](https://docs.nvidia.com/olympus-cpu-core-software-optimization-guide-dp12531-001v0-7.pdf#page=38)
also lists operation-group throughput. A group throughput is insufficient
to infer a lane count or a correspondence between instructions on two
ISAs. Use two capable positions as the control and keep six as a
separately identified sensitivity. The six positions are shared with
the scalar and packed arithmetic classes in both builds.

## Run

From the repository root with the same Summit prerequisites and a
Spike build supporting `rv64gcv_zvkned`, select the two-position case.

```sh
core=cove10
n=2
bash tests/sim/summit/build-terrace.sh "$core" terrace-metered
sim=$PWD/rtl/SummitNyte/rv64gc/build/$core/terrace-metered/VConfluence
out=$(mktemp -d)
SUMMIT_LATE=1 python3 -B tests/sim/summit/cove.py "$sim" "$out/rounds" --width "$n"
SUMMIT_LATE=1 python3 -B tests/sim/summit/delta.py "$sim" "$out/half"
```

Select `core=cove10x6` and `n=6` together to change the number of
capable positions. The guest bytes and boundaries stay fixed.

For the two-position setting, 570 instructions and 372 vector results
match Spike. Direct memory takes 716 clocks. The same cache-backed
guest with added wait 5 takes 3,354. A second program tests disabled
state and illegal overlap with three illegal-instruction traps and
four vector results in 52 retirements. The two memory modes take
157 and 638 clocks respectively.

The direct independent interval has 192 instructions in 96 retirement
clocks. The dependent interval has 64 in 127 clocks, giving exactly
63 two-clock gaps. With the cache and added wait these spans become
540 and 174. Count grants and stalls separately. A delay in delivering
the next instructions can lengthen the observed gap without changing
the recurrence of the execution unit. Both scalar and round operations
receive positions on 27 direct and 28 cached edges.

## Change the number of capable positions

Both settings take their grants from the same pool of six. The table
uses inclusive retirement spans for just the independent and dependent
groups. The last column includes the entire first guest.

| Memory | Capable | 192 independent | 64 dependent | All 570 |
|---|---:|---:|---:|---:|
| Direct | 2 | 96 | 127 | 716 |
| Direct | 6 | 32 | 127 | 651 |
| Cached, wait 5 | 2 | 540 | 174 | 3,354 |
| Cached, wait 5 | 6 | 535 | 174 | 3,354 |

The direct six-position run grants six rounds together on 32 clocks.
The cached run does so on 24. Scalar and round operations share 14
and 20 clocks respectively. Count the full program separately. Five
clocks disappear from one cached interval while the start-to-stop time
in clocks stays the same. No clock frequency is assumed.

For each guest, all four runs have identical ELF bytes, architectural
retirements and vector register results when clock labels are removed.
Both settings also pass the disabled-state and overlap test in 157
direct and 638 cached clocks.

The separate two-context peer test on the six-position build checks
the interval from `_start` through the last instruction before
`barrier` against Spike for each hart. It covers 2,052 and 2,049
retirements. There are five startup instructions per hart before
this interval and another 32 and 14 retirements from the barrier
through termination. That gives whole-run totals of 2,089 and 2,068.
The whole run includes 144 clocks with concurrent floating-point issue.
