# Fold8 and integer work at rename

The eight shared slots, data memory, recovery and two architectural
contexts come from [Relay8](RELAY.md). Fold8 can finish two classes of
integer instructions without sending them to a compute slot. Each keeps
its original PC, destination allocation, place in the window and retirement
record. A consumer reads an ordinary physical register. No reference
counting or architectural register aliasing is necessary.

| SUMMIT_FOLD | Action at allocation |
| --- | --- |
| 0 | Original scheduling |
| 1 | Copy an available integer operand into a fresh physical register |
| 2 | Write a literal or provably zero result to a fresh physical register |
| 3 | Enable both independent tests |

SUMMIT_RELAY independently selects the speculative memory policies.
The direction predictor is unchanged.

## Which values are known?

[Fold.scala](../../../rtl/SummitNyte/rv64gc/src/main/scala/scabook/riscv/Fold.scala)
recognizes ADDI with a zero immediate, ADD, OR and XOR with one zero
register, and SUB with x0 on the right. The physical source comes from
the progressively updated rename map. An earlier destination in this
same group can still have a ready bit left over from a previous owner.
The implementation rejects that copy even when the bit is set. It also
rejects sources still awaiting their values. A speculative load may have
woken a consumer. If verification fails, the existing recovery invalidates
the younger consumer and all its copies.

A sign-extended LUI or ADDI from x0 has a constant result. XOR and SUB
of identical register names give zero, as does SUBW of identical names.
A general ADDIW with immediate zero still sign extends a word and has to
execute. The predicates exclude writes to x0. The original length of a
compressed instruction still determines its successor.

In PackedWindow.scala the two tests feed the destination write, completion
bits and scheduler mask together. Another source read and another route to
the physical registers can cost area or cycle time. These tests measure
clock counts and issued instructions only.

## Reproduction

Use a fresh OUT directory and the project prerequisites in [README.md](README.md).
Run from the repository root.

~~~sh
v=tests/sim/summit
s=rtl/SummitNyte/rv64gc/build/fold/terrace/VConfluence
JOBS=2 bash "$v/build-terrace.sh" fold terrace
python3 -B "$v/fold.py" "$s" "$OUT/direct" --direct
python3 -B "$v/fold.py" "$s" "$OUT/cached"
export SUMMIT_FOLD=3 SUMMIT_RELAY=3
python3 -B "$v/relay.py" "$s" "$OUT/relay-direct" --direct
python3 -B "$v/relay.py" "$s" "$OUT/relay-cached"
python3 -B "$v/confluence.py" "$s" "$OUT/shared"
for check in faults stress recurrence; do
    python3 -B "$v/$check.py" "$OUT/$check" "$s"
done
~~~

Five targeted programs run with two memory services, two waits and four
settings. Compare the complete architectural streams against Spike.
The fresh-name program on direct RAM at wait 0 gives a small example.

| Mode | Retirements | Grants | Clocks | Accepted copies | Accepted literals |
| --- | ---: | ---: | ---: | ---: | ---: |
| 0 | 915 | 939 | 1,664 | 0 | 0 |
| 1 | 915 | 811 | 1,664 | 128 | 0 |
| 2 | 915 | 838 | 1,643 | 0 | 101 |
| 3 | 915 | 710 | 1,643 | 128 | 101 |

Do 128 fewer grants imply fewer clocks? Here the machine finished
the same 915 instructions in 1,664 clocks with either policy. Freeing a
slot saves time only if other work can exploit it. The two counts alone
cannot identify the limiting dependency.
The 224 candidates split into 128 copies, nine same-group writes and
87 unavailable sources. A speculative count includes instructions that
may disappear on recovery. Compare keptMoves and keptLiterals for the
retired subset.

In the recovery test, a load supplies the dividend and the source of
a copy. Twenty-four taken branches wait for division. Each fall-through
would copy the loaded value, copy it again and store it. The target
rewrites the same architectural register and consumes the new result.
With copies enabled all 24 first copies took the shortcut on direct RAM
at wait zero. None retired. The second copies were rejected by the
same-group check. The final load verified that the sentinel stayed zero.
All 164 retirements matched Spike.

Use identical GU100 images, linker and timer boundaries from [Crest](CREST.md).
Each launch starts with empty caches. The output directory is unique per
policy and image.

~~~sh
fold_gu() {
    SUMMIT_RELAY="$1" SUMMIT_FOLD="$2" TERRACE_GU=1 \
        python3 -B "$v/duet.py" --images "$IMAGES" --case "$3" --harts 1 \
        --sim "$s" --out "$OUT/r$1-f$2/1-$3"
}
fold_gu 0 0 gzu
for image in gzu gzu-validation; do
    for mode in 1 2 3; do fold_gu 0 "$mode" "$image"; done
    fold_gu 2 3 "$image"
done
~~~

For the last pair of launches compare against Relay8 with policy 2.
The source-name policy had the fewest total clocks for the two single-hart
inputs in the previous study. This additional run tests their interaction.

## Cached signature checks

The protected RV64GC signature directory contains paired ELF and
reference files. Under host contention a correct execution can outlast
the default 90-second subprocess timeout. Run the full set with a
larger host allowance when needed.

~~~sh
SUMMIT_FOLD=3 SUMMIT_RELAY=3 python3 -B "$v/regression.py" --pmp \
    --jobs 2 --sim "$s" --out "$OUT/flat" --act "$ACT" --signature-timeout 900
~~~

The per-test simulation cap is still 2,000,000 clocks. For longer GU100
tests, the independent `duet.py --host-timeout` option sets the host
wait for each child. It defaults to 21,600 seconds. It has no effect
on the guest timer, simulated limit or reference comparison.
