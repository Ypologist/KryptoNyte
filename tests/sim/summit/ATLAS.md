# Atlas10 and wide execution after translation

In this configuration a hart can execute an instruction group using
addresses previously translated on its precise path. Keep the bare
machine, Terrace48 walker and [Brook10](BROOK.md) controls for comparison.
The personal page tables below are a SummitNyte experiment. They are
additional to the full translation machinery.

## Access contract

* [Atlas.scala](../../../rtl/SummitNyte/rv64gc/src/main/scala/scabook/riscv/Atlas.scala)
  adds direct-mapped records for fetch (32), read (64) and write (32)
  on each hart. Each record remembers one 4 KiB subpage, even within a
  superpage. Compare the entire virtual page number and reconstruct a
  physical address inside the 256 MiB RAM aperture at 0x80000000.
* Hart.scala admits a fetch on a successful precise fetch. An ordinary
  load or store must retire on the precise path to establish its own
  access class. A load alone never establishes write permission or dirty
  state. System instruction retirement, invalidation, traps and reset
  clear the records. Privilege transitions and page-table changes through
  the required synchronization therefore cannot inherit a stale entry.
* Protection.scala rejects the entire page if a PMP range boundary can
  split it. This includes a small higher-priority region in the middle.
  A rejected record sends execution through the ordinary precise checks.
  Restrict speculative fetch to packets contained in a certified page.
* PackedWindow.scala uses the physical address for the store queue,
  forwarding, ordering, bank and snoop checks. A missing data record
  suppresses the ordinary request. The precise path retries the virtual
  instruction. Only that path can initiate a walk, update the PTE or
  take the fault. Brook hints are disabled during translated execution.
  This is conservative. Translation pressure can serialize useful work.

## Run the directed tests

Use the [Summit prerequisites](README.md), a fresh OUT and a clean
environment. From the repository root run

~~~sh
v=tests/sim/summit
JOBS=1 bash "$v/build-terrace.sh" atlas10 terrace-metered
s=rtl/SummitNyte/rv64gc/build/atlas10/terrace-metered/VConfluence
python3 -B "$v/atlas.py" "$s" "$OUT/tests"
python3 -B "$v/atlas_interrupt.py" "$s" "$OUT/interrupt"
~~~

Six ELFs each run on direct RAM and the cached path with zero and five
added waits. The checker compares each complete retirement stream to
Spike. It checks wide progress separately. A serial implementation could
otherwise agree on the final value.

| Fixture | Retired | Purpose |
| --- | ---: | --- |
| atlas-alias | 4,056 | Alternate two user aliases and fault on the read-only neighbor |
| atlas-remap | 1,024 | Replace a mapping under the same ASID, fence, revoke write permission |
| atlas-pmp | 388 | Deny a naturally aligned region inside an otherwise accessible page |
| atlas-tor | 390 | Check the same interval using top-of-range protection |
| atlas-revoke | 405 | Reconfigure protection after repeated translated loads |
| sv48 | 221 | Repeat the precise Sv48, alias and mode-switch control |

With five waits and caches, the alias guest reached ten user retirements
on one edge. It took a store page fault at 0x3000000000b8. Neither
partial-page pattern used the translated data ports. On remap, the
rejected store had PC 0x80000154, cause 15 and address 0x40000008.

Two interrupt runs check the exact architectural prefix in RTL.
The machine handler sees 240 earlier stores before PC 0x80000bfc
on direct RAM, and 25 before PC 0x800001e8 with caches and five waits.
Each run retires all 1,152 supervisor body PCs once in order. The
timer changes the cut point, so these are architectural prefix checks,
not a same-clock Spike comparison.

Keep the full [Linux user-region experiment](linux/gu100) separate.
Boot, userspace entry, retirement in the wide path and verified
benchmark output are independent milestones. Passing these directed
tests gives no Linux performance number.
