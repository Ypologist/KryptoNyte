// Licensed under the Solderpad Hardware License v 2.1
package scabook.riscv
import chisel3._
import chisel3.util._

// RV64 four-byte grain. The architectural bus has naturally aligned
// data accesses of at most eight bytes. The pair of end words therefore
// covers every PMP granule touched, including a 32-bit instruction at +2.
class Protection extends Bundle {
  val cfg = Vec(16,UInt(8.W))
  val address = Vec(16,UInt(54.W))
  def permit(addr: UInt, size: UInt, mode: UInt, r: Bool, w: Bool, x: Bool): Bool = {
    val first = addr(55,2)
    val last = (addr + VecInit(0.U,1.U,3.U,7.U)(size))(55,2)
    val machine = mode === 3.U
    val entries = cfg.indices.map { k =>
      val hi = address(k)
      val lo = if (k==0) 0.U else address(k-1)
      val c = cfg(k)
      val shape = c(4,3)
      val keep = ~(hi ^ (hi+1.U))
      def hit(word: UInt) = MuxLookup(shape,false.B)(Seq(
        1.U -> (word >= lo && word < hi),
        2.U -> (word === hi),
        3.U -> ((word & keep) === (hi & keep))))
      val from = hit(first)
      val to = hit(last)
      val rwx = (!r || c(0)) && (!w || c(1)) && (!x || c(2))
      (from || to) -> (from && to && ((!c(7) && machine) || rwx))
    }
    !addr(63,56).orR && PriorityMux(entries :+ (true.B -> machine))
  }
}
