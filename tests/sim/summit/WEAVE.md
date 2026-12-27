# Weave10 — two shifts, one scheduling decision

Build on [Reach10](REACH.md). Keep the pooled two-hart scheduler, ten
architectural positions, eight basic integer starts and the same caches.
In each hart's accepted allocation prefix, look for an immediate left
shift feeding the next immediate right shift. Both operations must be
legal, both destinations nonzero, the widths identical, and the next
PC sequential. The second destination may differ from the first.
There is no new RISC-V instruction.

For XLEN choose left shifts of 56, 48 or 32. For W choose 24 or 16.
The right shift must be equal or smaller by at most three. These cases
extract an 8-, 16- or 32-bit field, optionally shifted left by zero
to three places. The arithmetic right shift sign extends the field.
For W operations the widest supported scaled field spans 19 bits, so
the ordinary word result still has the required sign extension.

* [Weave.scala](../../../rtl/SummitNyte/rv64gc/src/main/scala/scabook/riscv/Weave.scala)
  recognizes the pair and computes the second result directly from the
  original source. The first result still comes from the normal left shift.
* PackedWindow.scala keeps two ROB entries, two destination names and
  two retirement credits. It suppresses both ordinary and chained grants
  to a suffix. A kept prefix produces both results. Assertions check
  liveness, age adjacency, dependency and distinct physical names.
  Both retire in order, and a precise boundary may expose only the first.
* The monitor counts pair allocations, grants, committed suffixes and
  timer-selected committed suffixes separately. Allocation and issue can
  include later squashes. Only the timer-selected count has the GU timer
  denominator. An issued store fragment may resolve address, data or both.
  Across the job, addresses + data = store grants + joint resolutions.
  Redirects with a link remain single grants. Neither a new pipeline stage
  nor writing a second output establishes another independent issue event.

## Reproduce

Use the [build prerequisites](README.md) and a new OUT directory. Run the
directed tests before the two long benchmarks. IMAGES contains the original
GU100 gzu and gzu-validation directories from the Confluence procedure.

~~~sh
set -e
mkdir -p "$OUT"
v=tests/sim/summit
JOBS=1 bash "$v/build-terrace.sh" weave10 terrace
s=rtl/SummitNyte/rv64gc/build/weave10/terrace/VConfluence
python3 -B "$v/weave.py" "$s" "$OUT/pairs"
python3 -B "$v/weave_interrupt.py" "$s" "$OUT/irq"
bash "$v/workloads/field-model.sh" "$IMAGES" "$OUT/scan" >"$OUT/fields.csv"
for case in gzu gzu-validation; do
    TERRACE_GU=1 SUMMIT_GROVE=1 SUMMIT_RELAY=0 SUMMIT_FOLD=0 SUMMIT_WEAVE=1 \
        python3 -B "$v/duet.py" --images "$IMAGES" --case "$case" \
        --harts 1 --out "$OUT/$case" --host-timeout 86400 --sim "$s"
    echo 0 >"$OUT/$case/pass.rc"
done
~~~

Unset overrides for direct memory, rechecking and prefetch before the
cached runs. SUMMIT_WEAVE defaults to zero. The scanner checks the exact
input hashes and streams Spike through the timer boundaries. A dynamic
candidate can cross a dispatch boundary, miss fast execution or be
separated by a precise fallback. It provides an opportunity count.

The single-stream positive case combined 36 of 40 pairs on direct RAM
and 34 of 40 on cached memory. In the two-hart cached case the counts
were 83 of 96 and 35 of 40. The disabled and near-miss cases combined
none. The direct timer interrupt resumed at 0x80000c48 with the left
shift of 0xc1 still visible and 0xc0 in memory. The cache trial interrupted
at a different point and retired 319 of 328 issued pairs. These tests check
the visible prefix. They do not assert a particular interrupted pair
was itself combined.

## Same cached GU100 runs

Use one hart, ten positions, Grove mode 1, Fold and Relay disabled.
Compare against Reach10 with the same cache and predictor settings.
The guest validates its CRCs. Each complete run compares the ordered
retirement stream to Spike. The table counts only the timer interval.

| Input | Retired | Reach10 clocks | Weave10 clocks | IPC | Combined pairs |
| --- | ---: | ---: | ---: | ---: | ---: |
| Performance | 34,359,338 | 6,811,430 | 6,651,503 | 5.165650 | 718,843 |
| Validation | 34,352,963 | 6,687,244 | 6,553,156 | 5.242201 | 727,140 |

The timer counts a combined pair with its second retirement. This
captures 73.422% and 74.440% of the respective reference opportunities.
On performance the complete job took 6,661,170 clocks and made
38,997,552 issue grants. The difference in grants relative to Reach10
also includes speculative work and repeats. It cannot be derived by
subtracting the number of timed pairs. No physical timing is inferred.
