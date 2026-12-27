# Relay8 on SummitNyte

The [eight-wide Confluence control](CONFLUENCE.md) uses a real load
to release a dependent integer instruction. This experiment tests two
different reasons to release it earlier. Both contexts retain a separate
history and a separate retirement decision. No changes to the RISC-V
decoder, the binaries or the cache hit latency are required.

| SUMMIT_RELAY | Hypothesis at rename | Required verification |
| --- | --- | --- |
| 0 | Off. Same RTL, no guesses | Original load rules |
| 1 | A static load will repeat its last value | Compare the final extended result |
| 2 | A load will consume the most recent older store's register | Verify producer, address, width and result |
| 3 | Prefer an eligible store name, otherwise try the last value | Apply the selected check |

## Timing of a guess

1. Each hart trains on at most the oldest retiring nonzero-destination
   integer load in a cycle. A 256-entry table has full PC tags, a 64-bit
   last value, a store PC and two independent saturating three-bit counters.
   A new value starts at zero agreements. A matching store association
   starts at one occurrence. The default threshold is three in both
   cases. These are parameters in RelayPlan, not published vendor sizes.
2. The store queue keeps the physical name for its data operand. For
   policy 2, a qualifying store must still be in the queue or precede
   this load in the allocating group. The static producer PC and size
   must agree. A ready register can supply the bytes **before the address
   is known**. Reject recycled ready bits belonging to new names earlier
   in this group. Apply the load's truncation and sign or zero extension.
   The store protects the old source from release until at least this edge.
3. PackedWindow copies the prediction under the load's reserved physical
   name. It exposes the operand but leaves the actual load pending.
   This is speculative memory renaming by value copy. It does not merge
   physical destinations or require an extra reference count. Normal
   byte forwarding still needs a resolved address and sufficient coverage
   of the load. Unknown older addresses still block the real access.
4. Normal execution writes the real result. At in-order retirement compare
   the saved guess with it. A memory name must also match the immediately
   preceding store on this hart, including earlier stores accepted on this
   edge. Comparing just the bits would miss a coincidental value match.
   The peer-write poison and permission checks apply independently.
5. A failed check prevents the load and its entire suffix from retiring.
   Earlier effects stand. The precise engine resumes at the rejected
   instruction. Interrupts, serial handoff and replay empty the history.
   An ordinary branch squash discards the younger names and never trains
   on their loads. A speculative store may compute its operands but cannot
   publish. Do not infer protection against microarchitectural side channels.

The event line for each hart reports offers (vp, mr), validated offers
(okV, okR), rejected predictions (wrongV, wrongR) and alias failures
(a subset of wrongR). Discarded is the balance, including squashes and
unresolved offers at shutdown. A consumer is a granted instruction with
a still-tentative A or B source. Reissues and wrong paths can count.
The events describe the whole execution. The timed GU interval is shorter.

## Reproduction

Use the existing [toolchain](README.md) from the repository root. Set OUT
to a new absolute directory. Start without simulator overrides. Use a
different signature directory for every runtime policy, since the runner's
fingerprint does not contain environment variables.

~~~sh
set -eu
v="$PWD/tests/sim/summit"
p="$PWD/rtl/SummitNyte/rv64gc"
s="$p/build/relay/terrace/VConfluence"
mkdir -p "$OUT"
JOBS=8 bash "$v/build-terrace.sh" relay terrace
python3 -B "$v/relay.py" "$s" "$OUT/direct" --direct
python3 -B "$v/relay.py" "$s" "$OUT/cache"
export SUMMIT_RELAY=3
python3 -B "$v/rates.py" "$OUT/rates" "$s" --pooled
python3 -B "$v/confluence.py" "$s" "$OUT/owners"
python3 -B "$v/twin.py" "$OUT/fp" "$s"
~~~

The twelve memory/case combinations exercise both wait settings and all four
policies. The tests compare Spike streams and assert actual early use, stale
value rejection, equal-data wrong-address rejection, partial aliases, a trained load fault with a live destination, denied
accesses and dependent stores. Reuse the remaining Confluence protection,
interrupt, precise fault, cache, litmus, flat and nested signature commands
with the simulator and policy above. Reserve direct memory for the named
direct tests. The --pooled rate probe deliberately uses direct RAM, one hart,
four product slots, and reports the actual number of full retire groups.

With the [original 100-iteration images](CREST.md) in IMAGES, these are the
matched cold-cache runs. Keep the earlier Confluence receipts to compare
the policy-zero timing, and the two-context launches at exactly the same
load addresses.

~~~sh
run_gu() {
    SUMMIT_RELAY="$1" TERRACE_GU=1 python3 -B "$v/duet.py" \
        --images "$IMAGES" --case "$3" --harts "$2" --sim "$s" \
        --out "$OUT/$1/cached-$2-$3"
}
run_gu 0 1 gzu
for image in gzu gzu-validation; do
    for policy in 1 2 3; do run_gu "$policy" 1 "$image"; done
    run_gu 3 2 "$image"
done
~~~

See the [resource audit](../../../rtl/SummitNyte/rv64gc/OLYMPUS.md)
for published constraints, throughput and the remaining gaps. These are
architectural simulation results. This configuration has no measured
implementation clock.
