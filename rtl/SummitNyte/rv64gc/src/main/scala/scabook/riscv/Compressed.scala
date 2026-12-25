// Licensed under the Solderpad Hardware License v 2.1
package scabook.riscv

import chisel3._
import chisel3.util._

// RV64C. The original PC, instruction length and trap bits stay outside
// this purely combinational expansion. Zero denotes an illegal encoding.
object Compressed {
  def apply(x: UInt): UInt = {
    val out = WireDefault(0.U(32.W))
    val rd = x(11,7)
    val rs = x(6,2)
    val a = Cat(1.U(2.W), x(9,7))
    val b = Cat(1.U(2.W), x(4,2))
    val sp = 2.U(5.W)
    val z = 0.U(5.W)
    val imm = Cat(Fill(7,x(12)),x(6,2))
    val sh = Cat(x(12),rs)
    def i(op: Int,d: UInt,f: Int,s: UInt,n: UInt): UInt =
      Cat(n.pad(12)(11,0),s,f.U(3.W),d,op.U(7.W))
    def r(op: Int,d: UInt,f: UInt,s: UInt,t: UInt,sub: Bool): UInt =
      Cat(0.U(1.W),sub,0.U(5.W),t,s,f,d,op.U(7.W))
    def st(op: Int,f: Int,s: UInt,t: UInt,n: UInt): UInt =
      Cat(n.pad(12)(11,5),t,s,f.U(3.W),n(4,0),op.U(7.W))
    val lw = Cat(x(5),x(12,10),x(6),0.U(2.W))
    val ld = Cat(x(6,5),x(12,10),0.U(3.W))
    val ldsp = Cat(x(4,2),x(12),x(6,5),0.U(3.W))
    val sdsp = Cat(x(9,7),x(12,10),0.U(3.W))
    val ca = Cat(0.U(1.W),x(11,10))
    val sub = x(6,5) === 0.U
    val jump = Cat(Fill(10,x(12)),x(8),x(10,9),x(6),x(7),x(2),x(11),x(5,3),false.B)
    val branch = Cat(Fill(5,x(12)),x(6,5),x(2),x(11,10),x(4,3),false.B)
    val which = Cat(x(1,0),x(15,13))
    switch(which) {
      is(0.U) {
        val n = Cat(x(10,7),x(12,11),x(5),x(6),0.U(2.W))
        when(n.orR) { out := i(19,b,0,sp,n) }
      }
      is(1.U) { out := i(7,b,3,a,ld) }
      is(2.U) { out := i(3,b,2,a,lw) }
      is(3.U) { out := i(3,b,3,a,ld) }
      is(5.U) { out := st(39,3,a,b,ld) }
      is(6.U) { out := st(35,2,a,b,lw) }
      is(7.U) { out := st(35,3,a,b,ld) }
      is(8.U) { out := i(19,rd,0,rd,imm) }
      is(9.U) { when(rd.orR) { out := i(27,rd,0,rd,imm) } }
      is(10.U) { out := i(19,rd,0,z,imm) }
      is(11.U) {
        when(imm.orR) {
          when(rd === sp) {
            out := i(19,sp,0,sp,Cat(Fill(3,x(12)),x(4,3),x(5),x(2),x(6),0.U(4.W)))
          }.otherwise { out := Cat(Fill(15,x(12)),rs,rd,55.U(7.W)) }
        }
      }
      is(12.U) {
        when(ca === 0.U) { out := i(19,a,5,a,sh) }
          .elsewhen(ca === 1.U) { out := i(19,a,5,a,Cat(16.U(6.W),sh)) }
          .elsewhen(ca === 2.U) { out := i(19,a,7,a,imm) }
          .elsewhen(!x(12)) {
            out := r(51,a,VecInit(Seq(0,4,6,7).map(_.U(3.W)))(x(6,5)),a,b,sub)
          }.elsewhen(!x(6)) { out := r(59,a,0.U(3.W),a,b,sub) }
      }
      is(13.U) { out := Cat(jump(20),jump(10,1),jump(11),jump(19,12),z,111.U(7.W)) }
      is(14.U,15.U) {
        out := Cat(branch(12),branch(10,5),z,a,0.U(2.W),x(13),branch(4,1),branch(11),99.U(7.W))
      }
      is(16.U) { out := i(19,rd,1,rd,sh) }
      is(17.U) { out := i(7,rd,3,sp,ldsp) }
      is(18.U) { when(rd.orR) { out := i(3,rd,2,sp,Cat(x(3,2),x(12),x(6,4),0.U(2.W))) } }
      is(19.U) { when(rd.orR) { out := i(3,rd,3,sp,ldsp) } }
      is(20.U) {
        when(rs.orR) { out := r(51,rd,0.U(3.W),Mux(x(12),rd,z),rs,false.B) }
          .elsewhen(rd.orR) { out := i(103,Cat(0.U(4.W),x(12)),0,rd,z) }
          .elsewhen(x(12)) { out := "h00100073".U }
      }
      is(21.U) { out := st(39,3,sp,rs,sdsp) }
      is(22.U) { out := st(35,2,sp,rs,Cat(x(8,7),x(12,9),0.U(2.W))) }
      is(23.U) { out := st(35,3,sp,rs,sdsp) }
    }
    Mux(x(1,0) === 3.U,x,out)
  }
}
