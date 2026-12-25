// Licensed under the Solderpad Hardware License v 2.1
package scabook.riscv

import chisel3._
import chisel3.util._
import hardfloat._

// Registered composition of the public Berkeley HardFloat MulAddRecFN
// submodules. See prepare.py for the revision and BSD license. Retain all
// product bits until a single IEEE rounding operation. No FP state updates
// here: the result tag and exception flags travel together to retirement.
class FmaPipe(tagBits: Int) extends Module {
  val io = IO(new Bundle {
    val valid = Input(Bool())
    val cancel = Input(Bool())
    val inst = Input(UInt(32.W))
    val frm = Input(UInt(3.W))
    val tag = Input(UInt(tagBits.W))
    val a = Input(UInt(64.W))
    val b = Input(UInt(64.W))
    val c = Input(UInt(64.W))
    val out = Valid(new Bundle {
      val tag = UInt(tagBits.W)
      val data = UInt(64.W)
      val flags = UInt(5.W)
    })
  })
  // Operand capture / unpack / align / multiply / add / normalize / round.
  val latency = 7
  val valid = RegInit(0.U(latency.W))
  valid := Mux(io.cancel,0.U,Cat(valid(latency-2,0),io.valid))
  io.out.valid := valid(latency-1) && !io.cancel
  val out = io.out.bits
  out.tag := ShiftRegister(io.tag,latency)
  val i = RegNext(io.inst)
  val a = RegNext(io.a)
  val b = RegNext(io.b)
  val c = RegNext(io.c)
  val rm = Mux(i(14,12) === 7.U, RegNext(io.frm),i(14,12))
  val ordinary = i(6,0) === 83.U
  val add = ordinary && !i(28)
  val op = RegNext(Mux(ordinary,Cat(false.B,add && i(27)),i(3,2)))
  val double = ShiftRegister(i(25),5)
  def path(e: Int,s: Int): (UInt,UInt) = {
    val w = e+s
    val nan = ((((BigInt(1)<<e)-1)<<(s-1)) | (BigInt(1)<<(s-2))).U(w.W)
    val one = (((BigInt(1)<<(e-1))-1)<<(s-1)).U(w.W)
    def unbox(x: UInt) = if (w==64) x else Mux(x(63,32).andR,x(31,0),nan)
    val x = unbox(a)
    val y = unbox(b)
    val signedZero = Cat(x(w-1)^y(w-1),0.U((w-1).W))
    val pre = Module(new MulAddRecFNToRaw_preMul(e,s)).io
    pre.op := op
    pre.a := RegNext(recFNFromFN(e,s,x))
    pre.b := RegNext(recFNFromFN(e,s,Mux(add,one,y)))
    pre.c := RegNext(recFNFromFN(e,s,Mux(ordinary,Mux(add,y,signedZero),unbox(c))))
    val partial = RegNext(RegNext(pre.mulAddA) * RegNext(pre.mulAddB))
    val sum = RegNext(partial +& ShiftRegister(pre.mulAddC,2))
    val post = Module(new MulAddRecFNToRaw_postMul(e,s)).io
    post.mulAddResult := sum
    post.fromPreMul := ShiftRegister(pre.toPostMul,3)
    post.roundingMode := ShiftRegister(rm,4)
    val round = Module(new RoundRawFNToRecFN(e,s,0)).io
    round.invalidExc := RegNext(post.invalidExc)
    round.infiniteExc := false.B
    round.in := RegNext(post.rawOut)
    round.roundingMode := RegNext(post.roundingMode)
    round.detectTininess := 1.U
    val result = fNFromRecFN(e,s,round.out)
    val raw = Mux(result(w-2,s-1).andR && result(s-2,0).orR,nan,result)
    (if (w==64) raw else Cat("hffffffff".U(32.W),raw),round.exceptionFlags)
  }
  val (s,sf) = path(8,24)
  val (d,df) = path(11,53)
  out.data := RegNext(Mux(double,d,s))
  out.flags := RegNext(Mux(double,df,sf))
}
