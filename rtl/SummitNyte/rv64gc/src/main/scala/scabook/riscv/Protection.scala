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
  // Admission certificate for the whole speculative aperture, 0x80000000
  // through 0x8fffffff. A partial grant at a higher priority must prevent
  // fast admission even when a lower-priority range permits all of RAM.
  // The first rule alone suffices if its single interval covers both ends.
  // Other valid combinations fall back to the precise per-access check.
  def uniformRam(mode: UInt): Bool = {
    val machine = mode === 3.U
    val off = !cfg.map(_(4,3).orR).reduce(_ || _)
    val first = cfg(0)
    val hi = address(0)
    val loWord = (BigInt("80000000",16) >> 2).U(54.W)
    val hiWord = (BigInt("8fffffff",16) >> 2).U(54.W)
    val keep = ~(hi ^ (hi + 1.U))
    def contains(word: UInt): Bool = (word & keep) === (hi & keep)
    val full = (first(4,3) === 1.U && hi > hiWord) ||
      (first(4,3) === 3.U && contains(loWord) && contains(hiWord))
    (machine && off) || (full && (first(2,0).andR || (machine && !first(7))))
  }

  // A successful byte/word PMP check is not a certificate for its page
  // if *any* active range starts or ends inside the page. This conservative
  // test also catches a small higher-priority hole between the endpoints.
  def wholePage(addr: UInt): Bool = {
    val page = addr(55,12)
    def inside(boundary: UInt) = boundary(53,10) === page && boundary(9,0).orR
    !cfg.indices.map { k =>
      val hi = address(k)
      val lo = if(k==0) 0.U(54.W) else address(k-1)
      val torPartial = inside(hi) || inside(lo)
      // NAPOT contains at least a page iff its bottom nine bits are ones.
      val small = hi(53,10) === page && !hi(8,0).andR
      MuxLookup(cfg(k)(4,3),false.B)(Seq(
        1.U -> torPartial, 2.U -> (hi(53,10) === page), 3.U -> small))
    }.reduce(_ || _)
  }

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
