// Licensed under the Solderpad Hardware License v 2.1
package scabook.riscv

import chisel3._
import chisel3.util._
import hardfloat._

// Selected standard Zfh and Zvfh operations. One issue/return position
// per group. The low element also serves scalar H. No additional grants.
object Delta {
  def times(enabled: Boolean) = if(enabled) Inlet.times ++ Seq(6,13) else Inlet.times
  def scalarTimes(enabled: Boolean) = if(enabled) Shoal.long :+ 6 else Shoal.long
  def vectorTimes(enabled: Boolean) = if(enabled) Seq(11,14,13) else Seq(11,14)
  def paired(index: Int) = index==5 || index==6 || index==8

  def arithmetic(i: UInt,frm: UInt): Bool = {
    val f = i(31,27)
    val op = i(6,0)
    val rm = i(14,12)
    val allowed = X.member(op,67,71,75,79) ||
      (op===83.U && (f <= 3.U || (f===11.U && !i(24,20).orR)))
    allowed && i(26,25)===2.U && Mux(rm===7.U,frm<=4.U,rm<=4.U)
  }
  def classes(d: Decoded,v: VShape): UInt = {
    val vec = Inlet.arithmetic(d.inst)
    val base = Inlet.classes(d,v.wide)
    val h = Mux(vec,v.half,d.inst(26)) && base(6,3).orR
    Mux(h,Cat(vec,!vec,0.U(7.W)),base.pad(9))
  }
  def box(x: UInt) = Cat(Fill(48,1.U(1.W)),x(15,0))
  def unpack(x: UInt) = Mux(x(63,16).andR,x(15,0),Shoal.qnan(5,11))
  def field(a: UInt,j: Int) = a(16*j+15,16*j)
  def merge(parts: Seq[UInt],old: UInt,v: VShape) = {
    require(parts.length==8)
    Cat(parts.indices.reverse.map(j => Mux(v.active(j),parts(j)(15,0),field(old,j))))
  }
}

// For a scalar, NaN-box validation applies to all arithmetic sources,
// including a late addend. A vector element has no boxing requirement.
class DeltaShort(t: Int,late: Boolean) extends Module {
  val io = IO(new Bundle {
    val in = Input(new InletArgs(t))
    val addend = if(late) Some(Input(UInt(128.W))) else None
    val data = Output(Vec(3,UInt(128.W)))
    val flags = Output(Vec(3,UInt(5.W)))
  })
  val q = io.in
  val i = q.code
  val rm = Mux(i(14,12)===7.U,q.frm,i(14,12))
  val units = (0 until 8).map { j =>
    val u = Module(new ArithmeticPipe(5,11,late)).io
    def operand(x: UInt,vec: Bool): UInt = {
      val a = Delta.field(x,j)
      recFNFromFN(5,11,if(j==0) Mux(vec,a,Delta.unpack(x)) else a)
    }
    u.a := operand(q.a,q.vector)
    u.b := operand(q.b,q.vector)
    u.c := operand(q.c,q.vector)
    u.addend.foreach(_ := operand(io.addend.get,ShiftRegister(q.vector,2)))
    u.rm := rm
    u.op := Mux(i(6,0)===83.U,Cat(false.B,i(27)),i(3,2))
    u.result
  }
  for((d,k) <- Shoal.short.zipWithIndex) {
    val old = if(late && k==2) ShiftRegister(io.addend.get,2) else ShiftRegister(q.c,d)
    val shape = ShiftRegister(q.shape,d)
    val vec = ShiftRegister(q.vector,d)
    val values = units.map(_(k))
    val exc = values.map(_(20,16))
    io.data(k) := Mux(vec,Delta.merge(values,old,shape),Delta.box(values.head))
    io.flags(k) := Mux(vec,Inlet.flags(exc,shape),exc.head)
  }
}
