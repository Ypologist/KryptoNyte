# Terrace • a memory experiment for SummitNyte

Start with [Crest](CREST.md) at 0bce04291708c1100a3650faa402256ce2f9a65f.
The same four- and eight-wide packed windows, bypasses, speculation,
load probes and ordered store retirement now see finite-capacity caches.
Keep three uses of the hardware separate.

| Path | Requesters | Memory |
| --- | --- | --- |
| crest4 and crest8 | One packed window over bare RAM | Direct control, unchanged ELFs and timer |
| terrace4 and terrace8 | Corresponding Crest window and precise fallback | One physical core, 2 MiB last level |
| terrace-hart with terrace-pair | Two architectural harts, one per physical core | Two private hierarchies and 4 MiB shared, including OS translations |
| terrace-walk | Four clients, one address space | Standalone concurrency and fault test |

The protected Linux path retires one instruction at a time per hart. The
older Crest Twin experiment studies two threads on one physical core.
The two-core experiment here has a different resource budget. Use
`--direct` with a Terrace executable to bypass the cache slices while
keeping its translation hardware. This is useful for a matched Linux
control.

## What the model implements

The [Vera guide](https://docs.nvidia.com/dccpu/vera-perf-tuning-guide/vera-cpu-and-superchip.html)
gives geometry, transfer widths, and socket-scale measurements. The
[counter descriptions](https://docs.nvidia.com/dccpu/vera-perf-tuning-guide/measure-workload-perf-hw-perf-counters.html)
distinguish L1 and L2 victim writebacks, full-line L3 allocations and
streaming writes that skip allocation. L0 I-side events leave the
capacity and organization unspecified. We assume binary capacities and
use the documented L1, private unified L2 and translation dimensions.
The 164 MiB across 88 physical cores suggests 1.864 MiB per core on
average. Rounding to 2 MiB per core keeps an integral index. A second
thread does not increase this capacity. No 88-core experiment was run.

The remaining organization below is our choice. See
[Terrace.scala](../../../rtl/SummitNyte/rv64gc/src/main/scala/scabook/riscv/Terrace.scala)
and [TerraceMmu.scala](../../../rtl/SummitNyte/rv64gc/src/main/scala/scabook/riscv/TerraceMmu.scala).

* Line number modulo 8 selects a bank. Each bank holds its part of each
  level. A 64-byte line gives 32 local sets each of 4-way L1I and 6-way
  L1D, 512 of 8-way private L2 and 512 or 1,024 of 8-way shared L3. All
  keys cover the full 256 MiB platform RAM aperture. Address bits
  outside RAM cannot alias a cache key. One requester core can use a
  bank in a clock. The two-core harness rotates priority each edge.
* The Chisel slice stores every tag, valid bit, line and dirty bit. Its
  FIFO holds three unique outstanding miss records including the active
  refill. It coalesces equal requests for the same core and kind. Banks
  overlap misses. Within one bank the oldest refill owns the lower
  controller until its victim chain drains. Hits to other resident
  lines can proceed during the wait. A primary D miss takes priority
  over I allocation. A second D read can hit or retry as a primary.
  Fill installation owns the arrays for that edge.
* Ordinary data writes allocate and mark the current line dirty only at
  final acceptance. The two ports can update two banks or combine bytes
  on the same line in retirement order. Crest still forwards from its
  older stores. A stalled or faulting access changes no memory byte.
  MMIO and HTIF remain ordered. Page table operations and atomics on
  RAM go through the precise port. A denied access may fill a line.
  A failed atomic or store cannot publish its data.
* A single writable owner moves between private D, private unified L2
  and the shared victim cache. A different core reads the latest value
  by migrating that owner. Even a clean shared data read can cause a
  migration. A clean instruction copy may coexist. A refill snoops
  current owners before reading DRAM. A dirty victim carries full line
  data down the hierarchy, reaching DRAM only after last-level eviction.
  FENCE.I clears the issuing core's instruction validity after older
  stores. The wide decoder exits to the precise hart for fences.
* The Verilator platform instantiates the generated slice per bank,
  arbitrates the pins, merges presented store bytes and transfers at most
  one complete backing line per clock using rotating priority. An
  independent architectural RAM copy checks returned payloads and
  supplies signatures. Demand data comes from the RTL array. Internal
  arrays have combinational reads. This is a split RTL and simulator
  experiment without a synthesized interconnect, clock estimate, SRAM
  timing, streaming-store policy or calibrated DRAM controller.
* The Sv39 hart keeps 64 fully associative instruction translations,
  112 fully associative data translations and a common 512-set six-way
  store. A context change or SFENCE.VMA invalidates all ways after prior
  requests finish. Permission checks include access type, privilege,
  SUM, MXR and dirty state. Superpages cache individual 4 KiB translations.
  Each precise hart requests one translation at a time. The four-input
  test shares the same TLBs and has four independent Sv39 walkers.
  It serializes same-bank PTE updates and retains at most one refill per
  clock. A second client can complete without retaining its entry.
  There is no translated eight-wide Linux performance claim.

## Build and verify

Use the [Summit prerequisites](../../../rtl/SummitNyte/rv64gc/README.md).
Commands start in the repository root with absolute paths. Use a fresh
output directory. Build sequentially to limit host memory pressure.

```sh
set -eu
p="$PWD/rtl/SummitNyte/rv64gc"
v="$PWD/tests/sim/summit"
mkdir -p "$OUT"
for c in terrace4 terrace8; do JOBS=2 bash "$v/build-terrace.sh" "$c" terrace; done
JOBS=2 bash "$v/build-terrace.sh" terrace-hart terrace-pair
bash "$v/check-walk.sh"
four="$p/build/terrace4/terrace/VSummitSystem"
eight="$p/build/terrace8/terrace/VSummitSystem"
os="$p/build/terrace-hart/terrace-pair/VSummitHart"
for sim in "$four" "$eight" "$os"; do
    name=$(basename "$(dirname "$(dirname "$sim")")")
    d="$OUT/$name"; mkdir -p "$d"
    for test in subword forward selfmod ports evict96 evict2m spill chase; do
        python3 -B "$v/terrace.py" --case "$test" --sim "$sim" --out "$d" --footprint-kib 32
    done
    bash "$v/protection.sh" "$sim" "$d/pmp"
    python3 -B "$v/seip.py" "$sim" "$d/seip"
done
for kib in 96 128 512 3072 6144 8192; do
    python3 -B "$v/terrace.py" --case chase --sim "$os" --out "$OUT/large" \
       --wait 0 --footprint-kib "$kib"
done
```

Run the remaining [Crest gates](CREST.md) with the new executable
paths. For the serial hart only, add `--single-retire` to
`regression.py --pmp` and `guard.py`. This requires exactly one event
on each occupied clock. Keep the original width checks on both Crest
windows. Use the [nested ACT3 inputs](README.md), pinned litmus
directory and herd logs. These are bounded differential checks.

```sh
python3 -B "$v/sweep.py" "$os" "$ACT_TREE" "$OUT/act" --limit 25000000 --timeout 1200 -j1 --resume
python3 -B "$v/smp.py" --sim "$os" --out "$OUT/smp"
python3 -B "$v/litmus.py" "$LITMUS" "$OUT/litmus" "$os"
```

### Bank controls

```sh
for shape in terrace terrace-three terrace-narrow terrace-small terrace-half terrace-pair; do
    bash "$v/probe-terrace.sh" "$shape"
    bank="$p/build/probes/$shape/VTerraceSlice"
    "$bank" stride
    for kib in 32 80 96 128 512 3072 6144 8192; do "$bank" "$kib"; done
done
bank="$p/build/probes/terrace/VTerraceSlice"
TERRACE_MSHR=1 "$bank"
TERRACE_READS=1 "$bank"
TERRACE_L1=3 "$bank" 128
TERRACE_RANDOM=1 "$bank" 128
TERRACE_PREFETCH=1 "$bank" 128
```

A numeric argument chases a circular chain twice, one dependent access
per line. `stride` uses 32 KiB spacing, 3 to 7 nodes and 16 laps after
initialization. No argument checks hot bandwidth, conflicts, partial
writes, lower-level spills and saturation on the normal shape. The
two-core form checks owner migration. For 96 KiB D at three ways use
`terrace-three`. `terrace-narrow` uses 64 KiB D at four ways.
`terrace-small` uses 16/32/256/512 KiB at 2/4/4/4 ways.
`terrace-half` changes line size to 32 bytes, bank count to four and
read ports to one together. It is a sensitivity control for a different
shape. The other shapes use 64 bytes, eight banks, and two D read
ports per bank, with one capable of mutation. Up to four loads and two
stores are accepted overall.

Runtime defaults are one clock for a resident lookup, `TERRACE_L2=8`,
`TERRACE_L3=24` and `TERRACE_RAM=90`. The delay is selected at
inspection. A cold serialized access also includes allocation and
retry, giving 10, 26 or 92 clocks when uncontested. The optional
`TERRACE_L1` models extra retry delay at the pins and rechecks the tag.
`TERRACE_READS` can restrict both D reads to one, and `TERRACE_MSHR`
caps outstanding records at 1 to 3 per bank. Default replacement uses
a per-set rotating victim. `TERRACE_RANDOM=1` selects a seeded LFSR.
`TERRACE_PREFETCH=1` requests a following data line on an idle bank.
These are controlled cycle counts independent of NVIDIA's physical
latencies and bandwidth.

### Same workload, cold and primed

Use the pinned `CM`, `PORT`, compiler and checks in [CREST.md](CREST.md).
The direct runs use the original Crest binaries. For the cold experiment
record line addresses. Prime an otherwise reset system by replaying
those requests through the real banks against the original image before
counting clocks. No register, modified payload, predictor state or
prior retirement is transferred. This is an address-informed warm
control. It does not model an uninformed first invocation.

```sh
for w in 4 8; do
    for k in gzu gzu-validation; do
        mkdir -p "$OUT/c$w-cold/$k"
        exe="$p/build/terrace$w/terrace/VSummitSystem"
        TERRACE_GU=1 TERRACE_TRAIN="$OUT/c$w-cold/$k/addresses" \
          python3 -B "$v/gu100.py" --source "$CM" --port "$PORT" --sim "$exe" --case "$k" --out "$OUT/c$w-cold"
    done
done
for k in gzu gzu-validation; do
    mkdir -p "$OUT/c8-warm/$k"
    cp "$OUT/c8-cold/$k/code.elf" "$OUT/c8-warm/$k/"
    TERRACE_GU=1 TERRACE_PRIME="$OUT/c8-cold/$k/addresses" \
      python3 -B "$v/gu100.py" --sim "$eight" --case "$k" --out "$OUT/c8-warm"
done
```

Use `roi.txt` for the independent retirement meter. Require equal
`interval` first, last, timed and clocks from `rtl.log`. The
`hierarchy` counters span the harness and `timedHierarchy` covers
the inclusive timer clocks. `iAlloc/dAlloc` count new records, including
speculative work. A blocked request can retry many times. `snoopD`,
`l2Hit`, `l3Hit`, `peer` and `ramRead` partition completions by
source. A peer can supply data from D or L2. The `ld0` to `ld4` rows
give clock counts at zero, one and two accepted stores respectively.
Grants include speculative loads. Never sum overlapping retry, busy,
coalescing or full-queue counts as elapsed clocks.

### Linux process

Start with the existing [firmware and Linux root](linux/README.md).
Set `FW` to the directory containing `fw_jump.bin`, `linux/Image`,
`linux/machine.dts` and `linux/root`. This uses a fresh static Linux
port and the original five v1.02 source files. It never edits the
benchmark tree or the existing root. The U-mode process pins logical
CPU 0, which can be physical hart 1. Both the full boot and the
application's inclusive timer interval must pass.

```sh
for k in gzu gzu-validation; do
    bash "$v/linux/gu100/build-coremark.sh" "$CM" "$k" "$OUT/user"
    bash "$v/linux/gu100/build-initramfs.sh" "$FW/linux/root" "$k" "$OUT/user/$k"
    bash "$v/linux/gu100/spike-user.sh" "$OUT/user/coremark-$k"
    for mode in direct cached; do
        args=()
        if [[ $mode == direct ]]; then args+=(--direct); fi
        bash "$v/linux/gu100/run.sh" "$os" "$FW/fw_jump.bin" "$FW/linux/Image" \
          "$OUT/user" "$k" "$OUT/$mode-$k" "${args[@]}"
    done
done
```

The Linux port checks the seed, list, matrix, state and final CRCs.
It requires the short-duration warning. Ignore the placeholder
`get_time()` value. No score is computed here. The Spike shim maps the
same loadable bytes in U mode and supplies successful affinity, write
and exit calls to check the instruction count and exit status.
Only the booted RTL runs Linux. The measured clocks include interrupts
and kernel time within the region. The numerator counts U-mode commits
on the selected hart, so check the count against Spike and keep other
user jobs off that logical CPU. The bare-metal experiment additionally
compares every retirement against Spike. Keep the ELF identities and
the two experiments separate.

The reusable post-run check is `bash "$v/linux/gu100/check.sh" CASE LOGS`
for caches. Append `--direct` for the matching RAM control. It verifies
the six input hashes, the complete ordered UART markers and CRC tuple,
the boot-hart identity, U-mode count and interval arithmetic and both
shell-stop records. Use this check on completed logs if the outer shell
was interrupted. Keep the original exit status alongside the new check.
