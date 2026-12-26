// Licensed under the Solderpad Hardware License v 2.1
package scabook.riscv

import chisel3._
import chisel3.util._

// Eliminate integer moves from the scheduler by copying a ready operand
// under the allocated destination name. A distinct optimization recognizes
// constants which do not have to wait for either operand.
object Fold {
  def sourceB(d: Decoded): Bool = d.op === 51.U && d.r1 === 0.U

  def move(d: Decoded): Bool = {
    val addi = d.op === 19.U && d.func === 0.U && d.inst(31,20) === 0.U && d.r1.orR
    val ordinary = d.inst(31,25) === 0.U && X.member(d.func,0,4,6)
    val sub = d.inst(31,25) === 32.U && d.func === 0.U && d.r2 === 0.U
    val oneZero = d.r1.orR ^ d.r2.orR
    // ADDW/ADDIW sign extend their low word even with a zero operand.
    d.rd.orR && (addi || (d.op === 51.U && oneZero && (ordinary || sub)))
  }
  def literal(d: Decoded): Bool = {
    val same = d.r1 === d.r2
    val diff = d.func === 0.U && d.inst(31,25) === 32.U
    val xor = d.func === 4.U && d.inst(31,25) === 0.U
    val cancel = same && ((d.op === 51.U && (xor || diff)) || (d.op === 59.U && diff))
    val imm = d.op === 19.U && d.func === 0.U && !d.r1.orR
    d.rd.orR && (d.op === 55.U || imm || cancel)
  }
  def constant(d: Decoded): UInt = Mux(d.op === 55.U,X.immU(d.inst),
    Mux(d.op === 19.U,X.immI(d.inst),0.U(64.W)))
}

class FoldStats extends Bundle {
  val possible = UInt(4.W)
  val fresh = UInt(4.W)
  val unready = UInt(4.W)
  val moves = UInt(4.W)
  val literals = UInt(4.W)
  val keptMoves = UInt(4.W)
  val keptLiterals = UInt(4.W)
}
