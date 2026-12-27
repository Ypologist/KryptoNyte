// Licensed under the Solderpad Hardware License v 2.1
package scabook.riscv

import chisel3._
import chisel3.util._

// A pair still consumes two architectural decode, name and retirement
// positions. It has one independently schedulable operation and two results.
// Restrict recognition to ordinary legal immediate shifts in one allocation
// prefix. The pair cannot straddle a redirect, exception or another context.
class FieldSelect extends Bundle {
  val size = UInt(2.W)  // 0,1,2: byte, half word, word
  val arithmetic = Bool()
  val scale = UInt(2.W)
}
object Weave {
  def matchPair(a: Decoded, b: Decoded): Bool = {
    val x = a.inst
    val y = b.inst
    val l = x(25,20)
    val r = y(25,20)
    val rv64 = a.op === 19.U && X.member(l,56,48,32)
    val word = a.op === 27.U && X.member(l,24,16)
    val legal = !x(31,26).orR && !y(31) && !y(29,26).orR
    val dependency = a.rd.orR && a.rd === b.r1 && b.rd.orR
    legal && dependency && (rv64 || word) && a.op === b.op &&
      a.func === 1.U && b.func === 5.U && r <= l && (l-r) < 4.U &&
      X.next(a.pc,a.raw) === b.pc
  }
  def recipe(a: Decoded,b: Decoded): FieldSelect = {
    val out = Wire(new FieldSelect)
    val l = a.inst(25,20)
    out.size := Mux(l(3),0.U,Mux(l(4),1.U,2.U))
    out.arithmetic := b.inst(30)
    out.scale := l(1,0)-b.inst(21,20)
    out
  }
  // In parallel with the left shift, select and extend the original
  // low field. The residual shift never exceeds three. In the word
  // case the extracted field spans at most 16+3 bits, so the RV64 word
  // sign extension is already implied by arithmetic vs logical right.
  def extract(a: UInt, r: FieldSelect): UInt = {
    def field(n: Int) = Cat(Fill(64-n,r.arithmetic && a(n-1)),a(n-1,0))
    val v = Mux(r.size === 0.U,field(8),Mux(r.size === 1.U,field(16),field(32)))
    (v << r.scale)(63,0)
  }
}

class WeaveCount(w: Int) extends Bundle {
  val allocated = UInt(4.W)
  val issued = UInt(4.W)
  val retired = UInt(w.W)   // second instruction only
  val stores = UInt(4.W)
  val addresses = UInt(4.W)
  val data = UInt(4.W)
  val together = UInt(4.W)
  val links = UInt(4.W)
}

class PairState(n: Int, w: Int) {
  val head = RegInit(0.U(n.W))
  val tail = RegInit(0.U(n.W))
  val recipe = Mem(n,new FieldSelect)
  val issue = Wire(Vec(w,Bool()))
}
