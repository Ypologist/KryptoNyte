// Licensed under the Solderpad Hardware License v 2.1
package scabook.riscv

import chisel3._
import chisel3.util._

object Fjord {
  // Vector memory shares the opcodes but has different width encodings.
  // The shared decoder checks FS before admission. Compressed instructions
  // have already been expanded, while retirement retains their original bits.
  def scalar(size: UInt): Bool = X.member(size,1,2,3)
  def eligible(d: Decoded): Bool = X.member(d.op,7,39) && scalar(d.func)
  // Loads copy raw bits, including noncanonical NaNs. Word and halfword
  // results set all the unused high bits. Store formatting uses the byte
  // size from the SQ and never interprets its data as an FP number.
  def box(raw: UInt,size: UInt): UInt = MuxLookup(size,raw)(Seq(
    1.U -> Delta.box(raw), 2.U -> Cat(Fill(32,1.U(1.W)),raw(31,0))))
}

class FjordCount(w: Int) extends Bundle {
  private val countBits = log2Ceil(w+1)
  val loads = UInt(countBits.W)
  val stores = UInt(countBits.W)
  val forwarded = UInt(countBits.W)
  val replay = Bool()
}
