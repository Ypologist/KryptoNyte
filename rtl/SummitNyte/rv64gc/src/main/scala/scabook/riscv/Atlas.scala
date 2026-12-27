// Licensed under the Solderpad Hardware License v 2.1
package scabook.riscv

import chisel3._
import chisel3.util._

// Hit-only translation for the speculative engine. Only the precise hart
// can modify a PTE, initiate a walk, observe a device or take a fault.
// Each record certifies one access type on one 4 KiB subpage, even for a
// larger leaf. A read cannot certify a write (D and W can both differ).
class PageRecord extends Bundle {
  val vpn = UInt(52.W)
  val ppn = UInt(16.W) // 0x8....... only
}
class PageBank(n: Int) extends Bundle {
  require(isPow2(n) && n>=2)
  val valid = UInt(n.W)
  val pages = Vec(n,new PageRecord)
  def index(a: UInt): UInt = a(11+log2Ceil(n),12)
  def resolve(a: UInt): UInt = {
    val k = index(a)
    val r = pages(k)
    val ok = valid(k) && r.vpn === a(63,12)
    Mux(ok,Cat(8.U(36.W),r.ppn,a(11,0)),0.U(64.W))
  }
  def capture(clear: Bool, en: Bool, a: UInt, pa: UInt): Unit = {
    when(clear) { valid := 0.U }
      .elsewhen(en) {
        val k = index(a)
        pages(k).vpn := a(63,12)
        pages(k).ppn := pa(27,12)
        valid := valid | UIntToOH(k,n)
        assert(pa(63,28) === 8.U && pa(11,0) === a(11,0))
      }
  }
}
class PageViews extends Bundle {
  val translated = Bool()
  val fetch = new PageBank(32)
  val read = new PageBank(64)
  val write = new PageBank(32)
}
