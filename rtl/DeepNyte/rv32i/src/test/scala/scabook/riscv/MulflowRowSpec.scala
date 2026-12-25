// Licensed under the Solderpad Hardware License v 2.1
package scabook.riscv

import chisel3._
import chisel3.simulator.EphemeralSimulator._
import org.scalatest.flatspec.AnyFlatSpec
import scala.collection.mutable.ArrayBuffer

// Adapted from StreamPrecisionSpec at KryptoNyte 26d9f79.
class MulflowRowSpec extends ProductRowPrecisionChecks(DeepWindow.mulflow)
class MulflowPrecisionSpec extends ProductPrecisionChecks(DeepWindow.mulflow)
class MulflowSpec extends WindowChecks(DeepWindow.mulflow)

/** Black-box checks for D7's streamed commit and ordered retirement interface. */
abstract class ProductRowPrecisionChecks(config: Window) extends AnyFlatSpec {
  it should "preserve age and precise side effects while streaming rows" in {
    simulate(new RiscvSpeculative(config)) { dut =>
      val io = dut.io
      val base = 0x80000000L
      val stop = 0x00100073L // ebreak
      def value(x: UInt): Long = x.peek().litValue.toLong
      def high(x: Bool): Boolean = x.peek().litToBoolean
      def addi(rd: Int, imm: Int, rs: Int = 0): Long =
        (((imm & 0xfff) << 20) | (rs << 15) | (rd << 7) | 0x13).toLong
      def sw(rs2: Int, offset: Int, rs1: Int = 0): Long = {
        val imm = offset & 0xfff
        (((imm >> 5) << 25) | (rs2 << 20) | (rs1 << 15) | (2 << 12) |
          ((imm & 0x1f) << 7) | 0x23).toLong
      }
      def beq(rs1: Int, rs2: Int, offset: Int): Long = {
        val imm = offset & 0x1fff
        (((imm >> 12) << 31) | (((imm >> 5) & 0x3f) << 25) |
          (rs2 << 20) | (rs1 << 15) | (((imm >> 1) & 0xf) << 8) |
          (((imm >> 11) & 1) << 7) | 0x63).toLong
      }
      def reset(): Unit = {
        dut.reset.poke(true.B)
        dut.clock.step(2)
        dut.reset.poke(false.B)
        io.byteWindow.poke(false.B)
        io.mem.ready.poke(true.B)
        io.mem.error.poke(false.B)
        io.mem.rdata.poke(0.U)
      }
      def feed(program: Vector[Long], badFetch: Int = -1): Unit = {
        val word = ((value(io.fetchPc) - base) / 4).toInt
        for (lane <- 0 until 4) {
          io.fetch(lane).inst.poke(program.lift(word + lane).getOrElse(stop).U)
          io.fetch(lane).error.poke((word + lane == badFetch).B)
        }
      }
      def index(pc: Long): Int = ((pc - base) / 4).toInt

      // More than eight consecutive full rows. Every slot has a distinct
      // PC and result, so duplicate, skipped, or age-reordered retirement fails.
      val longProgram = Vector.tabulate(36)(i => addi(1, i)) :+ stop
      val seen = ArrayBuffer.empty[(Int, Int, Long)]
      reset()
      var cycles = 0
      while (!high(io.halted) && cycles < 180) {
        cycles += 1
        feed(longProgram)
        for (lane <- 0 until 4) {
          val c = io.retire(lane)
          if (high(c.valid)) {
            val i = index(value(c.pc))
            assert(i >= 0 && i < 36, s"unexpected retirement PC index $i")
            c.inst.expect(longProgram(i).U)
            c.rd.expect(1.U)
            c.data.expect(i.U)
            seen += ((i, lane, value(c.data)))
          }
        }
        dut.clock.step()
      }
      io.halted.expect(true.B)
      io.trap.pc.expect((base + 36 * 4).U)
      io.trap.cause.expect(3.U)
      assert(seen.map(_._1).toVector == (0 until 36).toVector,
        s"retirement order/count: ${seen.map(_._1)}")
      assert(seen.map(_._3).toVector == (0 until 36).map(_.toLong).toVector)

      // The oldest operation is a store. Hold its response while later rows
      // can enter the stream, then accept once and observe one store/retirement.
      val blocked = Vector(sw(1, 0), addi(2, 9), addi(3, 10), addi(4, 11),
        addi(5, 12), addi(6, 13), addi(7, 14), addi(8, 15), stop)
      reset()
      var waited = 0
      var blockedCycles = 0
      var storeAccepts = 0
      var passedStoreRow = false
      val blockedRetires = ArrayBuffer.empty[Int]
      while (!high(io.halted) && waited < 100) {
        waited += 1
        feed(blocked)
        val request = high(io.mem.valid)
        io.mem.ready.poke((!request || blockedCycles >= 12).B)
        io.mem.error.poke(false.B)
        if (request) {
          io.mem.addr.expect(0.U)
          io.mem.mask.expect(15.U)
          io.mem.wdata.expect(0.U)
          if (blockedCycles < 12) {
            blockedCycles += 1
            assert(!high(io.retire(0).valid), "store retired before its handshake")
            if (value(io.fetchPc) >= base + 32) passedStoreRow = true
          } else storeAccepts += 1
        }
        for (lane <- 0 until 4 if high(io.retire(lane).valid))
          blockedRetires += index(value(io.retire(lane).pc))
        dut.clock.step()
      }
      io.halted.expect(true.B)
      assert(passedStoreRow, "fetch stream did not advance while the oldest store was blocked")
      assert(storeAccepts == 1, s"store accepted $storeAccepts times")
      assert(blockedRetires.distinct.size == blockedRetires.size, "duplicate retirement while blocked")
      assert(blockedRetires == Seq(0, 1, 2, 3, 4, 5, 6, 7))

      // A fault in the next row follows one accepted older store. The younger
      // store must remain side-effect free, and retirement ends at the fault PC.
      val precise = Vector(sw(0, 4), addi(2, 21), addi(3, 22), addi(4, 23),
        addi(5, 24), addi(6, 25), sw(6, 8), addi(7, 27), stop)
      reset()
      val preciseRetires = ArrayBuffer.empty[Int]
      val writes = ArrayBuffer.empty[Long]
      var faultCycles = 0
      while (!high(io.halted) && faultCycles < 100) {
        faultCycles += 1
        feed(precise, badFetch = 5)
        val req = high(io.mem.valid)
        io.mem.ready.poke(true.B)
        io.mem.error.poke(false.B)
        if (req) {
          writes += value(io.mem.addr)
          io.mem.addr.expect(4.U)
        }
        for (lane <- 0 until 4 if high(io.retire(lane).valid))
          preciseRetires += index(value(io.retire(lane).pc))
        dut.clock.step()
      }
      io.halted.expect(true.B)
      io.trap.pc.expect((base + 20).U)
      io.trap.cause.expect(1.U)
      io.trap.tval.expect((base + 20).U)
      assert(writes.toVector == Vector(4L), s"unexpected store effects $writes")
      assert(preciseRetires.toVector == (0 until 5).toVector,
        s"fault retirement prefix $preciseRetires")

      // Taken branch redirects around a wrong-path store. Verify exact retire
      // PCs and that no memory request for the squashed store escapes.
      val redirect = Vector(beq(0, 0, 16), sw(0, 12), addi(1, 99), addi(2, 98),
        addi(3, 7), stop)
      reset()
      val redirectRetires = ArrayBuffer.empty[Int]
      val redirectWrites = ArrayBuffer.empty[Long]
      var redirectCycles = 0
      while (!high(io.halted) && redirectCycles < 100) {
        redirectCycles += 1
        feed(redirect)
        val req = high(io.mem.valid)
        io.mem.ready.poke(true.B)
        io.mem.error.poke(false.B)
        if (req) redirectWrites += value(io.mem.addr)
        for (lane <- 0 until 4 if high(io.retire(lane).valid))
          redirectRetires += index(value(io.retire(lane).pc))
        dut.clock.step()
      }
      io.halted.expect(true.B)
      io.trap.pc.expect((base + 20).U)
      io.trap.cause.expect(3.U)
      assert(redirectRetires.toVector == Vector(0, 4), s"redirect retirement $redirectRetires")
      assert(redirectWrites.isEmpty, s"wrong-path stores escaped: $redirectWrites")
    }
  }
}
