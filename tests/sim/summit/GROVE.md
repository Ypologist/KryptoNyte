# Grove8 and conditional branch direction

Grove8 keeps [Fold8](FOLD.md), [Relay8](RELAY.md), the [Confluence](CONFLUENCE.md)
eight-slot pool and [Terrace](TERRACE.md) memory. Set SUMMIT_GROVE once
before reset. The input is a configuration strap. Changing predictors in
flight is unsupported. SUMMIT_RELAY and SUMMIT_FOLD remain independent.

| SUMMIT_GROVE | Source of the direction bit |
| --- | --- |
| 0 | Original local predictor and legacy target-change training |
| 1 | Local fallback plus tagged geometric histories (TAGE) |
| 2 | TAGE plus a signed statistical corrector (SC) |

The hardware is an educational design. The general techniques are
described by [Seznec](https://jilp.org/cbp2016/paper/AndreSeznecLimited.pdf)
and [XiangShan](https://docs.xiangshan.cc/projects/design/en/kunminghu-v2r2a/frontend/BPU/TAGE-SC/).
Table sizes, hashes, thresholds and update rules here are design choices.

## Lookup, recovery and training

[Grove.scala](../../../rtl/SummitNyte/rv64gc/src/main/scala/scabook/riscv/Grove.scala)
allocates independent tables for each hart. Each tagged table has 1,024
entries, a valid bit, ten tag bits, a three-bit direction counter and a
usefulness bit. A folded halfword PC and the last 4, 12, 36 or 108 conditional
outcomes select each table. The longest matching history wins. A weak
unproven provider defers to the next shorter match or the local direction.
A miss in the prediction may allocate a longer entry or clear usefulness
on longer candidates if none is replaceable.

Three tables of 1,024 signed five-bit counters use the three shorter
histories and the TAGE prediction. Each counter has its own initialized
bit. The sum starts with a signed weight of 2 or 8 in favor of TAGE. An
absolute sum of at least 5 selects the sign of the sum. A wrong corrected
prediction or magnitude below 12 trains the counters. Tagged and corrector
storage totals 4 × 1,024 × 15 + 3 × 1,024 × 6 = 79,872 bits per hart,
excluding the base predictor, history, checkpoints and physical port costs.

In PackedSupply.scala a predicted taken instruction ends its block.
All the earlier accepted conditionals in that block therefore contribute
zeros to a lookup's history. The next block can inherit a final one.
The predictor computes all three answers in parallel. A FIFO entry and
then its window slot carry the lookup results and the preceding history.

In PackedWindow.scala, a redirect restores that prefix, appends the
resolved outcome for a conditional and drops descendants. The tagged
variants repair a wrong direction even if both outcomes lead to the same
address. On retirement, assertions compare every conditional's saved
prefix with committed history, including older outcomes from the same
group. All committed conditionals advance history. Only the oldest per
edge trains the tagged tables and SC. That lookup recomputes the provider
with current table values and the committed prefix. Fetch can therefore
use a different provider from the one trained later. The model below
trains immediately for every branch.

Mode 0 deliberately keeps the previous training and restoration rule
based on a change of PC. A taken branch to its fall-through trains a zero
there. Dormant shadow tables inherit this convention in mode 0. All modes
score actual outcomes with the ALU comparison bit. The distinction is
covered by two cases in grove.py. A first implementation matched all
2,376 retirement events but counted 157 taken branches instead of 159.
The revised test checks all 488 conditional outcomes by count, including
a compressed taken branch to its successor, the final sentinel and the
complete architectural stream.

## Reproduce the comparison

Use an empty OUT directory, the repository root and the exact GU100 image
root IMAGES from [Crest](CREST.md).

~~~sh
v=tests/sim/summit
s=rtl/SummitNyte/rv64gc/build/grove/terrace/VConfluence
JOBS=2 bash "$v/build-terrace.sh" grove terrace
for mask in 0 3; do
    python3 -B "$v/grove.py" "$s" "$OUT/cached-$mask" --relay "$mask" --fold "$mask"
    python3 -B "$v/grove.py" "$s" "$OUT/direct-$mask" --direct --relay "$mask" --fold "$mask"
done
bash "$v/workloads/grove-model.sh" "$IMAGES" "$OUT/model"
grove_gu() {
    SUMMIT_GROVE="$1" SUMMIT_RELAY="$2" SUMMIT_FOLD="$3" TERRACE_GU=1 \
        python3 -B "$v/duet.py" --images "$IMAGES" --case "$4" --harts 1 \
        --out "$OUT/g$1-r$2-f$3/1-$4" --sim "$s" --host-timeout 86400
}
for image in gzu gzu-validation; do
    for policy in 0 1 2; do grove_gu "$policy" 0 0 "$image"; done
done
~~~

The replay checks both ELF hashes. For these two images a conditional's
next PC determines its outcome unambiguously. Each has 794 static conditional
instructions and none branches to its own successor. This inference does
not hold for arbitrary code. The eight replay configurations start cold
and include the setup history. Only events between the same two GU
markers count toward direction error. No speculative execution, memory
service or simulated clocks enter the replay.

In the RTL log, timed=1 counts conditional retirement slots strictly
inside the driver's timer envelope, including partial groups. Only
timed=0 includes the two edge-wide counters trained and repaired. Ignore
their placeholder zeros in the timed row. A repair can involve a
different control transfer or a branch eventually squashed by an older
instruction. Direction errors, redirects and lost clocks measure
different events.

Use tageWrong and scWrong within one row to check
tageWrong + harmed = scWrong + fixed. On the short cold 405,020-instruction
program, SC fixed 169 and harmed 269. It made 3,495 errors against 3,395
for its TAGE shadow. A separate TAGE-only execution made 3,242 errors.
It took 94,735 clocks versus 95,412 with SC and 98,850 with local prediction.
Changing which path supplies the next block also changes when branches
train. The complete 36,696-instruction FIR program took 17,662 clocks
with local direction and 17,373 with either tagged choice.

## Timed seed sets

Use fresh caches and one active hart. The performance timer covers
34,359,338 instructions and the validation timer 34,352,963. The
architectural checker also covers setup and exit. The two CRCs are
988c and 844d. The timing comparison counts RTL clocks only.

| Tagged policy | Performance clocks | IPC | Wrong directions | Validation clocks | IPC | Wrong directions |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| TAGE | 6,998,028 | 4.909860 | 156,960 | 6,932,924 | 4.955047 | 133,955 |
| TAGE-SC | 7,097,641 | 4.840952 | 189,582 | 6,949,570 | 4.943178 | 138,557 |

With histories of 4, 12, 36 and 108, the 512-entry replay changed
performance errors from 27,625 to 29,407 and validation errors from
30,076 to 31,123 with correction. At 1,024 entries per table the
corresponding changes were 26,879 to 26,570 and 26,455 to 25,648.
Those are results from immediate training on the correct path.
The clocked implementation exposed a different tradeoff. Correction
cost 99,613 and 16,646 clocks. In the performance run it fixed 5,268
and spoiled 26,998 of the shadow provider's 167,852 errors. A shadow
answer uses the execution history of the selected predictor.

The TAGE-only performance run had 3,097,234 update edges for
5,236,215 conditional retirements across the whole job. All 5,233,995
timed branch outcomes were scored. Multiple retirements sharing one
update opportunity, intervening updates between lookup and training,
and wrong-path speculation can all contribute to the replay gap.
The counters do not isolate the cost of each factor.

The tagged-only policy takes fewer clocks for the pair of inputs.
Apply it again with the earlier store-name prediction and both rename
shortcuts under the original timer convention.

~~~sh
for image in gzu gzu-validation; do grove_gu 1 2 3 "$image"; done
~~~

| Input | Local with names and shortcuts | TAGE with names and shortcuts | Difference | IPC with TAGE |
| --- | ---: | ---: | ---: | ---: |
| Performance | 7,454,745 | 6,917,041 | −537,704 | 4.967346 |
| Validation | 7,482,633 | 6,956,074 | −526,559 | 4.938556 |

Relative to TAGE alone, jointly restoring the three earlier mechanisms
saved 80,987 clocks on performance and cost 23,150 on validation. The
two-input saving was 57,837. The group test does not isolate an
individual contribution. The hardware runs use the branch outcomes
at retirement. A full machine could also face additional clock or
storage costs from predictor lookups. No physical frequency, privileged
boot result or standardized benchmark score is implied.

## Regression scope

Mode zero reproduced the original 7,573,826 and 7,609,059 timed clocks
and complete job counters. The primary simulations ran on the tree at
c7d44314. The integration gate re-elaborated the hardware from a clean
checkout, checked the generated source list and compared executables
byte for byte. It repeated all 24 direction probes, 80 rename tests and
96 data-prediction tests. The earlier fault, stress, dependence and
interrupt probes also passed. The mode-2, Relay-3, Fold-3 regression
included 318 cached signature comparisons with waits zero and five,
the packed-retirement checks and 144 two-hart interleavings of 36 litmus
programs. All observed outcomes were allowed under the pinned model.
Coverage of these finite cases does not prove the memory model.

~~~sh
export SUMMIT_RELAY=3 SUMMIT_FOLD=3 SUMMIT_GROVE=2
for suite in relay fold; do
    python3 -B "$v/$suite.py" "$s" "$OUT/$suite-direct" --direct
    python3 -B "$v/$suite.py" "$s" "$OUT/$suite-cached"
done
python3 -B "$v/packed.py" --sim "$s" --out "$OUT/packed"
python3 -B "$v/smp.py" --sim "$s" --out "$OUT/smp"
bash "$v/protection.sh" "$s" "$OUT/protection"
python3 -B "$v/regression.py" --sim "$s" --pmp --jobs 1 --signature-timeout 1200 \
    --act "$ACT" --out "$OUT/flat"
python3 -B "$v/litmus.py" "$LITMUS" "$OUT/memory" "$s"
~~~
