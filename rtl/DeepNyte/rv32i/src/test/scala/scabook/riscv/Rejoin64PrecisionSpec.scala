// Licensed under the Solderpad Hardware License v 2.1
package scabook.riscv

import chisel3._
import chisel3.simulator.EphemeralSimulator._
import org.scalatest.flatspec.AnyFlatSpec
import scala.collection.mutable.ArrayBuffer

/** Directed integration check for conditional checkpoint rejoin on Spark64. */
class Rejoin64PrecisionSpec extends AnyFlatSpec {
  it should "rejoin a corrected branch without leaking younger stores or products" in {
    simulate(new RiscvSpeculative(DeepWindow.rejoin64)) { dut =>
      val io = dut.io
      val base = 0x80000000L
      val stop = 0x00100073L
      def value(x: UInt): Long = x.peek().litValue.toLong & 0xffffffffL
      def high(x: Bool): Boolean = x.peek().litToBoolean
      def u32(x: Long): Long = x & 0xffffffffL
      def addi(rd: Int, rs1: Int, imm: Int): Long =
        u32(((imm.toLong & 0xfffL) << 20) | (rs1.toLong << 15) | (rd.toLong << 7) | 0x13L)
      def lw(rd: Int): Long = u32((2L << 12) | (rd.toLong << 7) | 0x03L)
      def sw(rs2: Int, offset: Int): Long = {
        val x = offset.toLong & 0xfffL
        u32(((x >> 5) << 25) | (rs2.toLong << 20) | (2L << 12) | ((x & 31L) << 7) | 0x23L)
      }
      def beq(rs1: Int, rs2: Int, offset: Int): Long = {
        val x = offset.toLong & 0x1fffL
        u32((((x >> 12) & 1L) << 31) | (((x >> 5) & 0x3fL) << 25) |
          (rs2.toLong << 20) | (rs1.toLong << 15) | (((x >> 1) & 0xfL) << 8) |
          (((x >> 11) & 1L) << 7) | 0x63L)
      }
      def index(pc: Long): Int = ((pc - base) / 4).toInt

      // The older load-dependent branch targets word 10. The independent
      // younger branch redirects to word 12 while the load is outstanding.
      // An older store must survive. Younger stores and products
      // are squashed, then x5/x7 names are reused at the corrected target.
      val program = Map(
        0 -> addi(1, 0, 17),
        1 -> sw(1, 16),
        2 -> lw(5),
        3 -> beq(5, 0, 28),
        4 -> beq(0, 0, 32),
        5 -> addi(5, 0, 99),
        6 -> sw(5, 4),
        7 -> 0x02108333L, // mul x6,x1,x1
        8 -> addi(7, 6, 1),
        9 -> sw(7, 8),
        10 -> addi(7, 0, 41),
        11 -> addi(5, 5, 1),
        12 -> addi(8, 7, 1),
        13 -> sw(8, 12),
        14 -> stop)

      dut.permitPrivate.get.poke(false.B)
      dut.load2.foreach { port =>
        port.ready.poke(false.B); port.error.poke(false.B); port.data.poke(0.U)
      }
      dut.reset.poke(true.B)
      dut.clock.step(2)
      dut.reset.poke(false.B)
      io.byteWindow.poke(false.B)
      io.mem.ready.poke(false.B)
      io.mem.error.poke(false.B)
      io.mem.rdata.poke(0.U)

      val retired = ArrayBuffer.empty[(Int, Int, Long)]
      val requests = ArrayBuffer.empty[(Long, Long, Long)]
      val issued = ArrayBuffer.empty[Int]
      var waits = 0
      var repairs = 0
      var redirects = 0
      var targetIssuedBeforeResponse = false
      var cycle = 0
      while (!high(io.halted) && cycle < 220) {
        val first = index(value(io.fetchPc))
        for (lane <- 0 until 4) {
          io.fetch(lane).inst.poke(program.getOrElse(first + lane, stop).U)
          io.fetch(lane).error.poke(false.B)
        }

        val req = high(io.mem.valid)
        // Hold the initial load long enough for the younger branch and
        // wrong-path work to occupy the machine, then answer it with zero.
        val loadReq = req && value(io.mem.mask) == 0L
        val ready = req && (!loadReq || waits >= 44)
        io.mem.ready.poke(ready.B)
        io.mem.error.poke(false.B)
        io.mem.rdata.poke(0.U)
        if (req) {
          if (ready) requests += ((value(io.mem.addr), value(io.mem.mask), value(io.mem.wdata)))
          else waits += 1
        }

        val mask = value(dut.events.issueMask).toInt
        for (lane <- 0 until 4 if (mask & (1 << lane)) != 0) {
          val pc = index(value(dut.events.issuePc(lane)))
          issued += pc
          if (waits > 0 && !ready && pc == 12) targetIssuedBeforeResponse = true
        }
        if (high(dut.events.repair.get)) repairs += 1
        if (high(dut.events.redirect)) redirects += 1
        for (lane <- 0 until 4) {
          val rec = io.retire(lane)
          if (high(rec.valid)) {
            val pc = index(value(rec.pc))
            val rd = value(rec.rd).toInt
            retired += ((pc, rd, if (rd == 0) 0L else value(rec.data)))
          }
        }
        dut.clock.step()
        cycle += 1
      }

      io.halted.expect(true.B)
      assert(requests.count(_._2 == 0L) == 1, s"expected one load request, saw $requests")
      assert(requests.filter(_._2 != 0L) == Vector((16L, 15L, 17L), (12L, 15L, 42L)),
        s"older store must survive and only target store may follow, saw $requests")
      assert(repairs >= 2 && redirects >= repairs,
        s"expected the real repair path to fire (repairs=$repairs redirects=$redirects)")
      assert(issued.contains(7), "the discarded path did not launch its product")
      assert(targetIssuedBeforeResponse, s"rejoined target did not issue while load was blocked: $issued")
      assert(retired.toVector == Vector(
        (0, 1, 17L), (1, 0, 0L), (2, 5, 0L), (3, 0, 0L),
        (10, 7, 41L), (11, 5, 1L), (12, 8, 42L), (13, 0, 0L)),
        s"unexpected precise retirement/results: $retired")
      assert(!retired.exists(r => Set(5, 6, 7, 8, 9)(r._1)),
        s"wrong-path side effects retired: $retired")
    }
  }
}
