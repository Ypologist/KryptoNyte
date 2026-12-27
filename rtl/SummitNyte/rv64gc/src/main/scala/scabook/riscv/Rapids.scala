// Licensed under the Solderpad Hardware License v 2.1
package scabook.riscv

import chisel3._
import chisel3.util._

// Four unsigned partials. Only the high word needs the signed correction.
// Two registered edges and one completion port independent of signedness.
class RapidsProduct(tagBits: Int) extends ProductInterface(tagBits) {
  val parts = for(i <- 0 until 2; j <- 0 until 2) yield
    RegNext(io.a(32*i+31,32*i)*io.b(32*j+31,32*j))
  val negA = io.a(63) && X.member(io.func,1,2)
  val negB = io.b(63) && io.func===1.U
  val adjust = RegNext(Mux(negA,io.b,0.U) + Mux(negB,io.a,0.U))
  val outside = Cat(parts(3)-adjust,parts(0))
  val inside = (parts(1) +& parts(2)) << 32
  val complete = outside + inside
  val low = Mux(RegNext(io.narrow),X.word(complete),complete(63,0))
  io.out.bits := RegNext(Mux(RegNext(io.func.orR),complete(127,64),low))
  val valid = RegInit(0.U(2.W))
  valid := Mux(io.kill,0.U,Cat(valid(0),io.valid))
  io.out.valid := valid(1) && !io.kill
  io.dest := ShiftRegister(io.tag,2)
}

// One non-overlapping divide per lane. This is an open design choice
// for the published variable latency envelope. Skip leading zero groups,
// consume four dividend bits per step, then restore sign and word width.
// Divide by zero and MIN/-1 are ordinary architectural results.
class RapidsDivide extends DivisionInterface {
  val idle :: prepare :: step :: sign :: publish :: Nil = Enum(5)
  val state = RegInit(idle)
  val x = Reg(UInt(64.W))
  val y = Reg(UInt(64.W))
  val q = Reg(UInt(64.W))
  val r = Reg(UInt(64.W))
  val groups = Reg(UInt(5.W))
  val word = Reg(Bool())
  val remainder = Reg(Bool())
  val unsigned = Reg(Bool())
  val negative = Reg(Bool())
  val special = Reg(Bool())
  val result = Reg(UInt(64.W))
  io.busy := state =/= idle
  io.out.valid := state===publish && !io.kill
  io.out.bits := result
  when(io.kill) {
    state := idle
  }.otherwise {
    switch(state) {
      is(idle) {
        when(io.start) {
          def input(a: UInt) = Mux(io.narrow,Mux(io.unsigned,a(31,0),X.word(a)),a)
          x := input(io.a)
          y := input(io.b)
          word := io.narrow
          remainder := io.rem
          unsigned := io.unsigned
          state := prepare
        }
      }
      is(prepare) {
        val negX = !unsigned && x(63)
        val negY = !unsigned && y(63)
        val a = Mux(negX,-x,x)
        val b = Mux(negY,-y,y)
        val shortcut = !b.orR || a < b
        val skip = PriorityEncoder(Reverse(a))(5,2)
        groups := Mux(shortcut,1.U,16.U - skip)
        x := (a << Cat(skip,0.U(2.W)))(63,0)
        y := b
        q := Fill(64,!b.orR)
        r := Mux(shortcut,a,0.U)
        special := shortcut
        negative := Mux(remainder,negX,(negX ^ negY) && b.orR)
        state := step
      }
      is(step) {
        assert(groups.orR && groups <= Mux(word,8.U,16.U))
        var rem = r
        var quotient = q
        for(j <- 63 to 60 by -1) {
          val shifted = Cat(rem,x(j))
          val diff = shifted - y.pad(65)
          val fits = !diff(64)
          rem = Mux(fits,diff(63,0),shifted(63,0))
          quotient = Cat(quotient(62,0),fits)
        }
        when(!special) {
          assert(rem < y)
          r := rem
          q := quotient
        }
        x := Cat(x(59,0),0.U(4.W))
        groups := groups - 1.U
        when(groups===1.U) { state := sign }
      }
      is(sign) {
        val a = Mux(remainder,r,q)
        val restored = Mux(negative,-a,a)
        result := Mux(word,X.word(restored),restored)
        state := publish
      }
      is(publish) { state := idle }
    }
  }
}
