// Licensed under the Solderpad Hardware License v 2.1
package scabook.riscv

import chisel3._
import chisel3.simulator.EphemeralSimulator._
import org.scalatest.flatspec.AnyFlatSpec
import scala.collection.mutable.ArrayBuffer

/** Black-box precision checks for the speculative return address stack. */
class RasPrecisionSpec extends ReturnChecks(DeepWindow.ras)
class StackPrecisionSpec extends ReturnChecks(DeepWindow.stack)

abstract class ReturnChecks(config: Window) extends AnyFlatSpec {
  it should "repair speculative calls and report committed stale returns" in {
    simulate(new RiscvSpeculative(config)) { dut =>
      val io = dut.io
      val base = 0x80000000L
      val stop = 0x00100073L

      def value(x: UInt): Long = x.peek().litValue.toLong
      def high(x: Bool): Boolean = x.peek().litToBoolean
      def index(pc: Long): Int = ((pc - base) / 4).toInt
      def u32(x: Int): Long = java.lang.Integer.toUnsignedLong(x)
      def addi(rd: Int, imm: Int, rs: Int = 0): Long =
        u32(((imm & 0xfff) << 20) | (rs << 15) | (rd << 7) | 0x13)
      def jal(rd: Int, offset: Int): Long = {
        val imm = offset & 0x1fffff
        val encoded = ((((imm >> 20) & 1) << 31) | (((imm >> 1) & 0x3ff) << 21) |
          (((imm >> 11) & 1) << 20) | (((imm >> 12) & 0xff) << 12) |
          (rd << 7) | 0x6f)
        u32(encoded)
      }
      def jalr(rd: Int, rs: Int, imm: Int = 0): Long =
        u32(((imm & 0xfff) << 20) | (rs << 15) | (rd << 7) | 0x67)
      def bne(rs1: Int, rs2: Int, offset: Int): Long = {
        val imm = offset & 0x1fff
        val encoded = ((((imm >> 12) & 1) << 31) | (((imm >> 5) & 0x3f) << 25) |
          (rs2 << 20) | (rs1 << 15) | (1 << 12) |
          (((imm >> 1) & 0xf) << 8) | (((imm >> 11) & 1) << 7) | 0x63)
        u32(encoded)
      }
      def sw(rs2: Int, offset: Int, rs1: Int = 0): Long = {
        val imm = offset & 0xfff
        val encoded = ((((imm >> 5) & 0x7f) << 25) | (rs2 << 20) | (rs1 << 15) |
          (2 << 12) | ((imm & 0x1f) << 7) | 0x23)
        u32(encoded)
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
      def feed(program: Map[Int, Long]): Unit = {
        val first = index(value(io.fetchPc))
        for (lane <- 0 until 4) {
          val at = first + lane
          io.fetch(lane).inst.poke(program.getOrElse(at, stop).U)
          io.fetch(lane).error.poke(false.B)
        }
      }

      // x1 calls the first routine, which nests an x5 call. Its x5 return
      // lands at 9. A taken branch there squashes both an x5 call and a store.
      // The following x1 return must still use the committed call at PC 0.
      // The second x5 call/return exercises the other link register. Finally,
      // changing x1 after an x1 call makes the stacked target stale on purpose.
      val program = Map(
        0 -> jal(1, (8 - 0) * 4),
        1 -> jal(5, (16 - 1) * 4),
        2 -> jal(1, (24 - 2) * 4),
        3 -> jal(0, (30 - 3) * 4),
        8 -> jal(5, (20 - 8) * 4),
        9 -> bne(0, 1, (12 - 9) * 4),
        10 -> jal(5, (24 - 10) * 4),
        11 -> sw(1, 0),
        12 -> jalr(0, 1),
        16 -> jalr(0, 5),
        20 -> jalr(0, 5),
        24 -> addi(1, 100, 1),
        25 -> addi(2, 7),
        26 -> jalr(0, 1),
        28 -> jal(0, (30 - 28) * 4),
        30 -> stop)

      reset()
      val retired = ArrayBuffer.empty[Int]
      val writes = ArrayBuffer.empty[Long]
      var rasHits = 0
      var rasWrong = 0
      var cycles = 0
      while (!high(io.halted) && cycles < 160) {
        cycles += 1
        feed(program)
        rasHits += (if (high(dut.events.rasHit.get)) 1 else 0)
        rasWrong += (if (high(dut.events.rasWrong.get)) 1 else 0)
        io.mem.ready.poke(true.B)
        io.mem.error.poke(false.B)
        if (high(io.mem.valid) && value(io.mem.mask) != 0) writes += value(io.mem.addr)
        for (lane <- 0 until 4 if high(io.retire(lane).valid)) {
          val pcIndex = index(value(io.retire(lane).pc))
          retired += pcIndex
          io.retire(lane).inst.expect(program.getOrElse(pcIndex, stop).U)
        }
        dut.clock.step()
      }

      io.halted.expect(true.B)
      io.trap.pc.expect((base + 30 * 4L).U)
      io.trap.cause.expect(3.U)
      assert(retired.toVector == Vector(0, 8, 20, 9, 12, 1, 16, 2, 24, 25, 26, 28),
        s"retirement PCs: $retired")
      assert(writes.isEmpty, s"younger store escaped squash: $writes")
      assert(rasHits == 4, s"committed canonical return hits: $rasHits")
      assert(rasWrong == 1, s"committed wrong-target return hits: $rasWrong")

      // Block the head load long enough for ten nested calls to fill the
      // front end. Save x1 in x10..x19. Return to distinct sites, so the
      // oldest two calls lost at overflow have no BTB fallback on underflow.
      val levels = 10
      val entry = 1 + 4 * levels
      val nested = (0 until levels).flatMap { n =>
        val at = 1 + n * 4
        Seq(at -> addi(10+n, 0, 1), (at+1) -> jal(1, 12),
          (at+2) -> addi(1, 0, 10+n), (at+3) -> jalr(0, 1))
      }.toMap ++ Map(0 -> 0x00002103L, 3 -> stop, entry -> jalr(0, 1))
      val down = (0 until levels).flatMap(n => Seq(1+4*n, 2+4*n))
      val up = (1 until levels).reverse.flatMap(n => Seq(3+4*n, 4+4*n))
      reset()
      retired.clear()
      var delayed = 0
      var transfers = 0
      var held = 0
      var previous = -1L
      rasHits = 0
      cycles = 0
      while (!high(io.halted) && cycles < 300) {
        feed(nested)
        io.mem.ready.poke((delayed >= 40).B)
        if (high(io.mem.valid)) {
          io.mem.mask.expect(0.U)
          io.mem.addr.expect(0.U)
          if (delayed < 40) {
            if (value(io.fetchPc) == previous) held += 1
            previous = value(io.fetchPc)
            delayed += 1
          } else transfers += 1
        }
        if (high(dut.events.rasHit.get)) rasHits += 1
        dut.events.rasWrong.get.expect(false.B)
        dut.events.btbHit.foreach(_.expect(false.B))
        for (lane <- 0 until 4 if high(io.retire(lane).valid)) {
          retired += index(value(io.retire(lane).pc))
        }
        dut.clock.step()
        cycles += 1
      }
      io.halted.expect(true.B)
      io.trap.pc.expect((base + 12).U)
      io.trap.cause.expect(3.U)
      assert(delayed == 40 && transfers == 1 && held > 20)
      assert(retired.toVector == Seq(0) ++ down ++ Seq(entry) ++ up)
      assert(rasHits == config.returnDepth, s"overflow hits: $rasHits")

      // JALR x5,0(x1) is a coroutine switch. It replaces the top with
      // its own link. On the cold redirect the committed stack must
      // retain the outer x5 call underneath that new top.
      val coroutine = Map(
        0 -> jal(5, 16), 1 -> stop,
        4 -> addi(6, 0, 5), 5 -> jal(1, 20),
        6 -> jalr(0, 5),
        10 -> jalr(5, 1), 11 -> addi(5, 0, 6), 12 -> jalr(0, 5))
      reset()
      retired.clear()
      rasHits = 0
      cycles = 0
      while (!high(io.halted) && cycles < 120) {
        feed(coroutine)
        if (high(dut.events.rasHit.get)) rasHits += 1
        dut.events.rasWrong.get.expect(false.B)
        for (lane <- 0 until 4 if high(io.retire(lane).valid)) {
          retired += index(value(io.retire(lane).pc))
        }
        dut.clock.step()
        cycles += 1
      }
      io.halted.expect(true.B)
      io.trap.pc.expect((base + 4).U)
      assert(retired.toVector == Vector(0, 4, 5, 10, 6, 11, 12))
      assert(rasHits == 2)
    }
  }
}
