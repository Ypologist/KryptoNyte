# Harbor10 and shared execution budgets

Harbor10 starts from [Cove10](COVE.md) and the [grant audit](CENSUS.md).
It changes the number of complex integer starts from four to two and
adjusts the product return positions. Keep the cumulative 160-slot hart,
late addends, shared half arithmetic, two vector round positions and
the other settings. Use the per-hart results to check the limit under
competition. A second active hart does not create more units.

## Which widths are comparable?

The reference columns come from the [Vera whitepaper, Figure 2](https://dam-cdn.nvd.orangelogic.com/AssetLink/lptf1ea6nbw67y10wro347r4a3biqt0w.pdf#page=8),
[optimization guide sections 3 and 4](https://docs.nvidia.com/olympus-cpu-core-software-optimization-guide-dp12531-001v0-7.pdf)
and [system tuning guide](https://docs.nvidia.com/dccpu/vera-perf-tuning-guide/vera-cpu-and-superchip.html).
Both the ISA and counted unit matter. The diagram's allocation and commit
labels use micro-operations. The optimization guide counts macro-operations
at dispatch and separates individually issued work. Summit counts RISC-V
instructions or groups of internal grants at named boundaries. Matching a
width below does not establish identical work per clock.

| Boundary | Public reference | Summit implementation and limit |
|---|---|---|
| Instruction bytes and path | 128 B, up to two predicted taken transfers | Two requests of 64 B. Primary requests win, the second block needs a matching successor. Grove history and statistical correction are selectable design choices. Horizon has a four-entry route queue and 512-entry table per context. |
| Delivery and decode | 16 instructions into a 48-entry queue, ten decoders | SharedDecode in Reach.scala shares 48 records between two order lists, admits a prefix of up to 16 compressed or standard instructions and passes up to ten through full decode. |
| Rename, allocation and commit | Ten per clock at the named diagram boundaries | Up to ten architectural slots at each boundary. Fold copies a ready value or produces selected constants in a fresh register. Weave can share execution without deleting a slot or increasing the allocation limit. |
| Window, names, load/store and branch state | No exact counts assumed | Per hart, 160 ring entries, up to 160 unfinished, 96 initial register names and 160 extra names. At most 96 live loads, 64 live stores and 160 branch credits within the same ring. These are ceilings, not additive capacities or a claim of 160 complete map copies. |
| Issue, basic integer and control | Eight basic integer and four branch opportunities | Ten grants total, with at most eight basic integer positions and four branch grants. A ready independent multiply can share the edge with basic operations. No inference about which Olympus units could be combined. |
| Integer product and divide | Two complex positions | Two shared launch positions. A divide reserves a free iterative lane and a launch position. Remaining launch positions can take products. A later divide result and a product can arrive together. A busy iterative lane need not accept another divide. |
| Data | Four loads, two store addresses and two store data | Up to four packed reads and two packed writes. Address and value readiness are separate. An address calculation, store-data capture, forwarded result and cache transfer are different events. Do not infer a separate measured pair of data buses from a count of stores. |
| Floating-point and packed arithmetic | Six 128-bit positions, two long paths | Six shared FP/group positions. Scalar H/S/D and selected unmasked packed arithmetic use the same grant and completion budgets. Divide and square root share a pair. Two positions also support selected standard rounds. Each group retains one instruction identity. |
| Threads | Spatial two-thread policy | Two architectural contexts share grants dynamically. One can use all ten. Both have local rename, recovery and in-order retirement. This differs from fixed spatial partitioning. |

The [Basin](BASIN.md) limits, [Rapids](RAPIDS.md) arithmetic,
[Reach](REACH.md) delivery, [Atlas](ATLAS.md) protected execution and
[Terrace](TERRACE.md) hierarchy remain separate experiments. The cached
profile uses the lab's eight banks and 64-byte lines, 64 KiB 4-way I,
96 KiB 6-way D, 2 MiB 8-way L2 and the single-core 2 MiB shared-cache
model. Three miss slots, line mapping and the 8/24/90 clock delays are
simulation choices. Translation retains Sv39 and the optional Sv48 path.
The lookaside parameters are 64 instruction, 112 data, 512 sets times
six ways at the next level and up to four walkers. The precise controller
and cached page records constrain actual concurrency. No claim of a
full socket cache, proprietary replacement policy or particular L0 size.

## Reproduce the two product settings

```sh
out=$(mktemp -d)
export SUMMIT_GROVE=1 SUMMIT_FOLD=3 SUMMIT_WEAVE=1 SUMMIT_LATE=1
export SUMMIT_RELAY=0 SUMMIT_TIDE=0 SUMMIT_AHEAD=0 SUMMIT_BROOK=0
for core in cove10 harbor10
do
    n=4
    if test "$core" = harbor10; then n=2; fi
    bash tests/sim/summit/build-terrace.sh "$core" terrace-metered || exit 1
    sim=$PWD/rtl/SummitNyte/rv64gc/build/$core/terrace-metered/VConfluence
    python3 -B tests/sim/summit/harbor.py "$sim" "$out/$core" --width "$n" || exit 1
    python3 -B tests/sim/summit/harbor.py "$sim" "$out/$core" --width "$n" --check || exit 1
done
```

Check each hart against Spike up to its barrier, verify publication and
exit, and reconcile the class histograms. Direct RAM and cached runs
with five added waits use the same guests. A class grant can include
replayed or subsequently cancelled work. Retirement is a separate event.
The control uses four product positions but still only two dividers.
The product path changes while total issue width stays fixed.

## What changed on the same inputs?

Whole guest clocks below include setup, publication and any polling.
The arithmetic mixes contain independent products interleaved with
division and remainder. In the split case one context executes products
and its peer executes the divisions.

| Guest | Active | Direct four | Direct two | Cached four | Cached two |
|---|---:|---:|---:|---:|---:|
| 128 products | 1 | 74 | 106 | 726 | 727 |
| 48 products and 16 divides | 1 | 201 | 201 | 548 | 547 |
| Same mix on each | 2 | 370 | 370 | 735 | 785 |
| Split between contexts | 2 | 212 | 213 | 875 | 875 |

The direct 128-product probe has 32 full grant clocks and 42 without
a complex grant on Cove10. Harbor10 has 64 full clocks and the same
42 without a complex grant. That accounts for all 32 extra clocks.
The delayed probe costs just one additional clock. More product lanes
cannot increase demand when the next operations are unavailable.

For a second comparison use the two [Rapids](RAPIDS.md) functional
images and the Grove 1, Fold 3, Weave 1 controls. Run from cold state
with default cache delay and without five extra waits. Across each
row the unmodified input, Spike stream and all output checks match.
The first two hardware columns count whole execution clocks.

| Program | Retired | Cove10 | Harbor10 | Cove IPC | Harbor IPC |
|---|---:|---:|---:|---:|---:|
| FIR, 1,024 outputs | 36,696 | 16,466 | 17,216 | 2.22859 | 2.13151 |
| CoreMark, one functional iteration | 405,020 | 85,381 | 85,375 | 4.74368 | 4.74401 |

These rows restore the corresponding Rapids10x4 and Rapids10 results.
All inherited counters are identical with the route queue disabled.
The additional operation classes do not add another gain on these
images. Keep the four-start preset for a throughput comparison. The
two-start preset matches the selected integer budget. Neither row
establishes performance on the 100-iteration timed region.
