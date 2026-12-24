// Licensed under the Solderpad Hardware License v 2.1
package scabook.riscv

import chisel3._
import chisel3.util._

object LaneMultiplier {
  val stages = 4
}

/** One product per clock, from registered operands to the lane's existing WB register.
  * The lane owns the valid bits and the speculative destination. Only data move here.
  */
class LaneMultiplier extends Module {
  val io = IO(new Bundle {
    val a = Input(UInt(32.W))
    val b = Input(UInt(32.W))
    val fn = Input(UInt(2.W)) // RV32 funct3[1:0] for MUL/MULH/MULHSU/MULHU
    val result = Output(UInt(32.W))
  })

  // Start with an unsigned product. For each negative signed operand
  // subtract the other operand in the high word. The cross term vanishes
  // modulo 2^64. Complement both masked corrections and add two at bit
  // 32, so no partial-product generator needs a carry-propagating negate.
  val signedA = (io.fn === 1.U || io.fn === 2.U) && io.a(31)
  val signedB = io.fn === 1.U && io.b(31)
  val rows = (0 until 32).map { i =>
    (Mux(io.b(i), io.a, 0.U) << i).pad(64)
  } ++ Seq(
    Cat(~Mux(signedA, io.b, 0.U), 0.U(32.W)),
    Cat(~Mux(signedB, io.a, 0.U), 0.U(32.W)),
    (BigInt(2) << 32).U(64.W))

  private def reduce(in: Seq[UInt]): Seq[UInt] =
    in.grouped(3).flatMap {
      case Seq(x, y, z) =>
        val carry = (x & y) | (x & z) | (y & z)
        Seq(x ^ y ^ z, Cat(carry(62, 0), false.B))
      case tail => tail
    }.toSeq

  private def stage(in: Seq[UInt], levels: Int): Seq[UInt] =
    Seq.iterate(in, levels + 1)(reduce).last.map(v => RegNext(v))

  val first = stage(rows, 2)   // 35 -> 24 -> 16
  val middle = stage(first, 3) // 16 -> 11 -> 8 -> 6
  val last = stage(middle, 3)  // 6 -> 4 -> 3 -> 2
  require(last.size == 2)
  val high = ShiftRegister(io.fn.orR, LaneMultiplier.stages - 1)
  // Every byte forms both sums before the incoming carry is known.
  // An incoming carry passes through when every column has x | y.
  // Form all eight carry-ins in parallel from the lower byte ranges.
  val x = last.head.asTypeOf(Vec(8, UInt(8.W)))
  val y = last.last.asTypeOf(Vec(8, UInt(8.W)))
  val zero = (0 until 8).map(i => x(i) +& y(i))
  val one = (0 until 8).map(i => ~((~x(i)) + (~y(i))))
  val propagate = (0 until 8).map(i => (x(i) | y(i)).andR)
  val product = VecInit((0 until 8).map { i =>
    val carry = (0 until i).map { j =>
      ((j+1) until i).foldLeft(zero(j)(8))((c, k) => c && propagate(k))
    }.foldLeft(false.B)(_ || _)
    Mux(carry, one(i), zero(i)(7, 0))
  }).asUInt
  io.result := Mux(high, product(63, 32), product(31, 0))
}
