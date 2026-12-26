# Testing the cumulative RV64GC window

See the [feature crosswalk](../../../rtl/SummitNyte/rv64gc/CREST.md).
Run from the repository root. Use the existing SummitNyte toolchain,
Python with pyelftools, a Linux host with anonymous pipes and file
descriptors under `/dev/fd`, and absolute paths. Keep results outside
the source tree. Every build below invokes sbt and Verilator with
assertions and lint. These are large elaborations. Build sequentially
on a memory-limited host.

## Architecture checks

Set `OUT` to a new writable directory. The ACT3 fixtures are the prepared
flat ELF/signature directory (`ACT_FLAT`) and the nested RV64GC run
(`ACT_TREE`, including the reference summary and one signature per
test). See [the verification notes](README.md). These are historical
differential checks, not current ISA certification.

```sh
set -eu
v="$PWD/tests/sim/summit"
p="$PWD/rtl/SummitNyte/rv64gc"
for c in crest4 crest8; do
    JOBS=3 bash "$v/build-wide.sh" "$c"
    exe="$p/build/$c/VSummitSystem"
    d="$OUT/$c"
    mkdir -p "$d"
    python3 -B "$v/packed.py" --sim "$exe" --out "$d/probes"
    bash "$v/protection.sh" "$exe" "$d/pmp"
    python3 -B "$v/regression.py" --pmp --sim "$exe" --out "$d/dir" --act "$ACT_FLAT" --jobs 2
    bash "$v/fma.sh" "$d/fma" "$exe"
    for test in faults stress recurrence interrupt; do
        python3 -B "$v/$test.py" "$d/$test" "$exe"
    done
    python3 -B "$v/sweep.py" "$exe" "$ACT_TREE" "$d/act" --limit 25000000 --timeout 1200 -j3 --resume
done
```

A signature is reusable only after both the fingerprint (simulator,
input, reference, waits and cycle limit) and actual output bytes agree.
The wall timeout is independent of the simulated cycle limit. The PMP
entrance grants supervisor access explicitly before running the Sv39
fixture. The architectural tests also exercise denials. A terminal host
store followed by younger arithmetic exposed an early version that let
the younger operation retire. `deviceWord` now reserves this doubleword
for precise execution. The simulator keeps its post-store check.

The asynchronous timer fixture derives an expected prefix from `mepc`.
For a saved position after `p` instructions of an increment/store train,
the register must contain the ceiling of `p/2` and memory must contain
the floor. Require one timer interrupt, a return to the exact next PC,
each of the 1,536 instructions retired once, and the final memory value.
A reference interpreter need not interrupt at the same physical cycle.

## Fixed GU100 applications

Use GCC 14.2.0 (14.2.0+19), the RISC-V bare-metal tools and LLD 21.1.8.
Set `CM` to the clean [CoreMark v1.02 source](https://github.com/eembc/coremark/tree/96a71e474305e2ba177bcc5427a46f5429582bc8)
and `PORT` to the original chapter archive's `coremark/riscv_baremetal`
directory. This external port is required. Its exact input hashes are in
[originals.txt](workloads/originals.txt). No benchmark files are downloaded
or redistributed. The driver checks the two linked ELF hashes before
measuring. It fixes a pointer-width typedef for LP64D, selects the seed
set in the port, and uses a no-print CRC harness. No kernel changes.

```sh
JOBS=3 bash "$v/build-wide.sh" paired
for c in paired crest4 crest8; do
    python3 -B "$v/gu100.py" --source "$CM" --port "$PORT" --out "$OUT/$c" \
      --sim "$p/build/$c/VSummitSystem"
done
```

For each seed set the checker verifies five CRCs and compares the
architectural retirement trace through the successful host store.
The relay drains any trailing Spike polling iterations and rejects any
other instruction after that store. This avoids closing the pipe while
Spike is still logging. Read `roi.txt` for the timed interval and `rtl.log`
for the full harness. The first counted PC is the return to 0x800016f4
from `start_time`. Include the last call to `stop_time` at 0x800016fa.
Both boundary clocks count once. The inputs fix 2,000 bytes, 100 iterations,
RV64GC, LP64D and `-O3 -funroll-loops`. The results are IPC measurements
on teaching images. There is no official CoreMark score.

## Shared banks and spatial multithreading

Set `LITMUS` to a clean checkout of
[the pinned RISC-V litmus suite](https://github.com/litmus-tests/litmus-tests-riscv/tree/08728edcd99c7e1819d2d4c6789df6d5299ccb69).
The basic programs test membership in allowed outcomes under four waits.
They do not exhaust all interleavings.

```sh
JOBS=2 bash "$v/build-spatial.sh" crest-twin
exe="$p/build/crest-twin/VSpatial"
d="$OUT/twin"
mkdir -p "$d"
python3 -B "$v/twin.py" "$d/fp" "$exe"
python3 -B "$v/smp.py" --out "$d/smp" --sim "$exe"
python3 -B "$v/guard.py" "$d/guard" "$exe"
python3 -B "$v/interrupt.py" "$exe" "$d/interrupt"
python3 -B "$v/revalidate.py" "$exe" "$d/stale"
python3 -B "$v/litmus.py" "$LITMUS" "$d/litmus" "$exe"
for n in 1 2; do
    python3 -B "$v/duet.py" --images "$OUT/crest4" --case gzu --out "$d/perf-$n" --harts "$n" --sim "$exe"
done
```

`revalidate.py` forces a reader behind two divides. The other context
writes the shared word after an early read but before retirement. Require
a replay, a serial read of 136 and a single dependent store of 137.
`duet.py` loads two disjoint jobs and verifies linked text before and after
relocation. The launcher, separate stack setup and post-CRC rendezvous
are outside each timed region. The two streams use their own single-hart
Spike references. Compare two copies run serially on the same one-active
slice with the two-context makespan. A single Crest8 on direct RAM has
different resources and a different memory contract.

For operating system regression follow the [Linux recipe](linux/README.md)
with `build-protected.sh protected` and
`$p/build/protected/VSummitHart`. This two-control test checks OpenSBI,
the kernel and the shell separately from the shared-window and bare
performance tests.
