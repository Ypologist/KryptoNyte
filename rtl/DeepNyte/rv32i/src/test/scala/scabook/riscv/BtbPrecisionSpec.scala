// Licensed under the Solderpad Hardware License v 2.1
package scabook.riscv

import chisel3._
import chisel3.simulator.EphemeralSimulator._
import org.scalatest.flatspec.AnyFlatSpec
import scala.collection.mutable.ArrayBuffer

/** Black-box checks for the commit-trained, tagged JALR target table. */
class BtbPrecisionSpec extends TargetChecks(DeepWindow.btb(32))
class BtbifPrecisionSpec extends TargetChecks(DeepWindow.btbIf)

abstract class TargetChecks(config: Window) extends AnyFlatSpec {
  it should "predict committed JALR targets and preserve precise redirects" in {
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
      def lui(rd: Int, upper: Int): Long =
        u32(((upper & 0xfffff) << 12) | (rd << 7) | 0x37)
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
      def feed(program: Map[Int, Long], badFetch: Set[Int], armed: Boolean): Unit = {
        val first = index(value(io.fetchPc))
        for (lane <- 0 until 4) {
          val at = first + lane
          io.fetch(lane).inst.poke(program.getOrElse(at, stop).U)
          io.fetch(lane).error.poke((armed && badFetch(at)).B)
        }
      }
      def run(name: String, program: Map[Int, Long], expected: Vector[Int],
              badFetch: Set[Int] = Set.empty, armAfter: Int = -1, trapIndex: Int,
              trapCause: Int = 3, trapValue: Option[Long] = None, expectedWrites: Vector[Long] = Vector.empty,
              expectedBtbHit: Int = 0, expectedBtbWrong: Int = 0): Unit = {
        reset()
        val retired = ArrayBuffer.empty[Int]
        val writes = ArrayBuffer.empty[Long]
        var btbHits = 0
        var btbWrong = 0
        var cycles = 0
        while (!high(io.halted) && cycles < 160) {
          cycles += 1
          feed(program, badFetch, armAfter < 0 || retired.count(_ == armAfter) >= 2)
          btbHits += (if (high(dut.events.btbHit.get)) 1 else 0)
          btbWrong += (if (high(dut.events.btbWrong.get)) 1 else 0)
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
        io.trap.pc.expect((base + trapIndex * 4L).U)
        io.trap.cause.expect(trapCause.U)
        trapValue.foreach(v => io.trap.tval.expect(v.U))
        assert(retired.toVector == expected, s"$name retirement PCs: $retired")
        assert(writes.toVector == expectedWrites, s"$name store requests: $writes")
        assert(btbHits == expectedBtbHit, s"$name committed BTB hits: $btbHits")
        assert(btbWrong == expectedBtbWrong, s"$name committed BTB wrong-target hits: $btbWrong")
      }

      // The first JALR trains offset 64. The next is correct, then the
      // target changes to 80. The taken branch between visits forces
      // re-fetch after all prior training. A stale target fetch cannot trap.
      val warmAndRetarget = Map(
        0 -> lui(1, 0x80000),
        1 -> addi(1, 64, 1),
        2 -> addi(2, 3),
        3 -> addi(3, 1),
        4 -> jalr(0, 1),
        16 -> addi(2, -1, 2),
        17 -> bne(2, 3, (4 - 17) * 4),
        18 -> addi(1, 16, 1),
        19 -> jal(0, (4 - 19) * 4),
        20 -> jal(0, (24 - 20) * 4),
        24 -> stop)
      run("warm hit, same-PC target change, stale fault", warmAndRetarget,
        Vector(0, 1, 2, 3, 4, 16, 17, 4, 16, 17, 18, 19, 4, 20),
        badFetch = Set(16), armAfter = 16, trapIndex = 24, expectedBtbHit = 2, expectedBtbWrong = 1)

      // The same sequence with bit 1 set faults at the third JALR.
      // Its prediction neither trains nor authorizes any younger write.
      run("warm but misaligned", warmAndRetarget.updated(18, addi(1, 18, 1)),
        Vector(0, 1, 2, 3, 4, 16, 17, 4, 16, 17, 18, 19),
        trapIndex = 4, trapCause = 0, trapValue = Some(base + 82),
        expectedBtbHit = 1)

      // JALR sites at indices 2 and 34 are 128 bytes apart and collide
      // in the 32-entry table. A different tag must miss even on a valid line.
      val conflictProgram = Map(
        0 -> lui(1, 0x80000),
        1 -> addi(1, 64, 1),
        2 -> jalr(0, 1),
        16 -> jal(0, (30 - 16) * 4),
        30 -> addi(1, 96, 1),
        31 -> jal(0, (34 - 31) * 4),
        34 -> jalr(0, 1),
        40 -> addi(1, 32, 1),
        41 -> jal(0, (2 - 41) * 4),
        48 -> stop)
      run("full-tag collision", conflictProgram,
        Vector(0, 1, 2, 16, 30, 31, 34, 40, 41, 2), trapIndex = 48)

      // Cold JALR prediction is sequential, so a younger store can enter
      // behind it. The taken redirect must squash that store before the
      // ordered memory port accepts it.
      val preciseRedirect = Map(
        0 -> lui(1, 0x80000),
        1 -> addi(1, 32, 1),
        2 -> jalr(0, 1),
        3 -> sw(1, 0),
        4 -> stop,
        8 -> stop)
      run("precise older JALR and younger store", preciseRedirect,
        Vector(0, 1, 2), trapIndex = 8, expectedWrites = Vector.empty)
      // Reset must invalidate the entry just written at PC + 8.
      run("cold after reset", preciseRedirect, Vector(0, 1, 2), trapIndex = 8)
      // Two consecutive direct jumps and a conditional must never train
      // the indirect target table, even when a skipped JALR is also fetched.
      run("branch type and first transfer",
        Map(0 -> jal(0, 16), 1 -> jalr(0, 0), 4 -> jal(0, 16),
            5 -> sw(0, 0), 8 -> bne(0, 0, 12), 9 -> stop),
        Vector(0, 4, 8), trapIndex = 9)
    }
  }
}
