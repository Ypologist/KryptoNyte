// Licensed under the Solderpad Hardware License v 2.1
package scabook.riscv

import chisel3._
import chisel3.util._

object Atomic {
  def apply(fn: UInt, original: UInt, rhs: UInt, word: Bool): UInt = {
    val a = Mux(word,X.word(original),original)
    val b = Mux(word,X.word(rhs),rhs)
    val signed = a.asSInt < b.asSInt
    val less = a < b
    MuxLookup(fn,b)(Seq(0.U -> (a+b),4.U -> (a^b),8.U -> (a|b),12.U -> (a&b),
      16.U -> Mux(signed,a,b),20.U -> Mux(signed,b,a),
      24.U -> Mux(less,a,b),28.U -> Mux(less,b,a)))
  }
}
