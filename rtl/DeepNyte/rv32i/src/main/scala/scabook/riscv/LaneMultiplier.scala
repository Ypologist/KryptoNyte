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
class LaneMultiplier(withAdd: Boolean = false) extends Module {
  val io = IO(new Bundle {
    val a = Input(UInt(32.W))
    val b = Input(UInt(32.W))
    val fn = Input(UInt(2.W)) // RV32 funct3[1:0] for MUL/MULH/MULHSU/MULHU
    val result = Output(UInt(32.W))
    val addend = if (withAdd) Some(Input(UInt(32.W))) else None
    val sum = if (withAdd) Some(Output(UInt(32.W))) else None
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

  // Move reduction forward into available M1/M2 time. This makes both
  // byte sums and local propagation available at the M3/M4 boundary.
  val first = stage(rows, 3)   // 35 -> 24 -> 16 -> 11
  val middle = stage(first, 4) // 11 -> 8 -> 6 -> 4 -> 3
  val last = reduce(middle)    // M3 starts with 3 -> 2, then byte sums
  require(last.size == 2)
  val high = ShiftRegister(io.fn.orR, LaneMultiplier.stages - 1)
  // Every byte forms both sums before the incoming carry is known.
  // An incoming carry passes through when every column has x | y.
  // Form all eight carry-ins in parallel from the lower byte ranges.
  val x = last.head.asTypeOf(Vec(8, UInt(8.W)))
  val y = last.last.asTypeOf(Vec(8, UInt(8.W)))
  val chunks0 = RegNext(VecInit((0 until 8).map(i => x(i) +& y(i))))
  val chunks1 = RegNext(VecInit((0 until 8).map(i => ~((~x(i)) + (~y(i))))))
  val carryP = RegNext(VecInit((0 until 8).map(i => (x(i) | y(i)).andR)))

  // M4 combines only group carries and the low/high selection.
  val product = VecInit((0 until 8).map { i =>
    val carry = (0 until i).map { j =>
      ((j + 1) until i).foldLeft(chunks0(j)(8))((c, k) => c && carryP(k))
    }.foldLeft(false.B)(_ || _)
    Mux(carry, chunks1(i), chunks0(i)(7, 0))
  }).asUInt
  io.result := Mux(high, product(63, 32), product(31, 0))

  // Optional integer compound. Retain the producer result above. Share
  // the entire reduction tree through the first part of M3. The second
  // result needs only the low 32 bits of (carry + sum + addend).
  if (withAdd) {
    val third = Cat(0.U(32.W), ShiftRegister(io.addend.get, 2))
    val pair = reduce(last :+ third)
    val a = pair.head(31, 0).asTypeOf(Vec(4, UInt(8.W)))
    val b = pair.last(31, 0).asTypeOf(Vec(4, UInt(8.W)))
    val sum0 = RegNext(VecInit((0 until 4).map(i => a(i) +& b(i))))
    val sum1 = RegNext(VecInit((0 until 4).map(i => ~((~a(i)) + (~b(i))))))
    val pass = RegNext(VecInit((0 until 4).map(i => (a(i) | b(i)).andR)))
    io.sum.get := VecInit((0 until 4).map { i =>
      val carry = (0 until i).map { j =>
        ((j + 1) until i).foldLeft(sum0(j)(8))((c, k) => c && pass(k))
      }.foldLeft(false.B)(_ || _)
      Mux(carry, sum1(i), sum0(i)(7, 0))
    }).asUInt
  }
}
