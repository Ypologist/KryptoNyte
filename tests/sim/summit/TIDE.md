# Tide10 — guessing that two addresses will differ

Start at [Weave10](WEAVE.md). Ordinary store forwarding already
uses known addresses and data. [Relay8](RELAY.md) can instead name a
likely producer. Tide tests a different proposition. Can a younger
ordinary RAM load read the hierarchy before every older store has an
address? An unresolved store might alias it. There is no guess about
the value or the physical register that will hold it.

## Contract

1. The store queue checks byte ranges in age order. Pass an unresolved
   address only with no known overlapping bytes. Keep the existing path
   for forwarding, partial overlap, atomics, ordered accesses, permissions
   and faults. An early read uses an existing data port and bank.
2. On successful speculative completion, set a bit on this live load in
   the hart's reorder buffer. This tracks a compulsory validation. Neither
   a denied attempt nor a forwarded value creates this obligation.
3. Resolve older stores and re-read before retirement. Use a real port
   and wait for it. Compare the extended load value with the speculative
   result. The retirement prefix cannot step past a failed comparison or
   a fault. Resume precise execution at the offending instruction.
   Retain the existing checks on peer stores and on older stores in the
   retirement group. A squash discards the bit with its slot.
4. The monitor reports attempts, successful starts, validation probes
   including retries, and completed outcomes. A started load whose check
   never completes contributes to abandoned. Waiting counts the sum of
   outstanding bits across clocks. It is measured in load-clocks and can
   exceed the number of clocks. An entry that remains live until the
   simulator stops also contributes to the residual.

See [Tide.scala](../../../rtl/SummitNyte/rv64gc/src/main/scala/scabook/riscv/Tide.scala)
and PackedWindow.scala in the same directory. The option defaults off.
Keep the all-load recheck override unset for a selective comparison.

## Reproduce

Use a fresh OUT and the [normal tools](README.md).

~~~sh
set -e
mkdir -p "$OUT"
v=tests/sim/summit
JOBS=1 bash "$v/build-terrace.sh" tide10 terrace
s=rtl/SummitNyte/rv64gc/build/tide10/terrace/VConfluence
python3 -B "$v/tide.py" "$s" "$OUT/tests"
python3 -B "$v/tide_faults.py" "$s" "$OUT/faults"
python3 -B "$v/tide_peer.py" "$s" "$OUT/peer" >"$OUT/peer.log"
for case in gzu gzu-validation; do
    TERRACE_GU=1 SUMMIT_GROVE=1 SUMMIT_RELAY=0 SUMMIT_FOLD=0 \
        SUMMIT_WEAVE=1 SUMMIT_TIDE=1 python3 -B "$v/duet.py" \
        --images "$IMAGES" --case "$case" --harts 1 --sim "$s" \
        --out "$OUT/$case" --host-timeout 86400
    echo 0 >"$OUT/$case/pass.rc"
done
~~~

Use the same GU100 images as the predecessor and leave direct memory
and prefetch overrides unset. Compare with SUMMIT_TIDE=0. Each program
has its own output directory.

The first test runs seven programs, two memory services and both
settings. Each of these cached programs retires 470 instructions.

| Probe | Off clocks | On clocks | Started | Checked equal | Changed | Abandoned |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| Separate | 1,731 | 1,714 | 32 | 32 | 0 | 0 |
| Alias | 1,635 | 4,139 | 35 | 0 | 30 | 5 |
| Byte | 1,766 | 4,038 | 40 | 0 | 32 | 8 |

The second test uses a single-hart fault injection switch,
`--revoke-after-read`, for the denial case only. A successful early
read is followed by denied access to that aligned eight-byte word.
The reference uses inaccessible memory for the architectural read.
Check cause 5, the earlier store, the load destination and the missing
younger store. The other two guests exercise a squashed read and one
ordered read of the model's zero-valued software-interrupt register.
That last test establishes exclusion from early reads for this address.

The third test requires a specific interleaving. On the cached run hart
zero read early at clock 248, hart one wrote at 284, read its own
independent address at 411 and hart zero replayed at 532. Its dependent
store committed at 543. The observed snoop canceled the validation
before a separate probe. The test checks the trace order, both private
outcomes and the visible shared result. A future scheduling change might
require retuning the independent delay in this test. There is no claim
that Spike chooses the same racing schedule.
