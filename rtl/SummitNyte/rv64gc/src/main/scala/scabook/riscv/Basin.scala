// Licensed under the Solderpad Hardware License v 2.1
package scabook.riscv

import chisel3._

// Admission credits per hart. A live slot owns a rotating physical
// destination even if that instruction does not write a register. A
// check on live instructions therefore also bounds the rename surplus.
// An unfinished instruction keeps a scheduling credit while its result
// travels, so a redirect can re-enable it without overflowing the limit.
// This measures a replay-reserved queue, not a compacting issue queue.
class BasinCounts extends Bundle {
  val live = UInt(8.W)
  val unfinished = UInt(8.W)
  val controls = UInt(8.W)
  val loads = UInt(8.W)
  val stores = UInt(8.W)
}
