// Licensed under the Solderpad Hardware License v 2.1
package scabook.riscv

import chisel3._
import chisel3.simulator.EphemeralSimulator._
import org.scalatest.flatspec.AnyFlatSpec
import scala.collection.mutable.ArrayBuffer

/** Directed black-box checks for checkpointed partial rollback behind a stalled load. */
class CheckpointPrecisionSpec extends RecoveryChecks(DeepWindow.checkpoint)
class PrefixPrecisionSpec extends RecoveryChecks(DeepWindow.prefix)

abstract class RecoveryChecks(config: Window) extends AnyFlatSpec {
  it should "repair a younger redirect while preserving precise load and branch recovery" in {
    simulate(new RiscvSpeculative(config)) { dut =>
      val io = dut.io
      val base = 0x80000000L
      val stop = 0x00100073L
      def value(x: UInt): Long = x.peek().litValue.toLong
      def high(x: Bool): Boolean = x.peek().litToBoolean
      def u32(x: Int): Long = java.lang.Integer.toUnsignedLong(x)
      def addi(rd: Int, rs1: Int, imm: Int): Long =
        u32(((imm & 0xfff) << 20) | (rs1 << 15) | (rd << 7) | 0x13)
      def lw(rd: Int, offset: Int = 0, rs1: Int = 0): Long =
        u32(((offset & 0xfff) << 20) | (rs1 << 15) | (2 << 12) | (rd << 7) | 0x03)
      def beq(rs1: Int, rs2: Int, offset: Int): Long = {
        val imm = offset & 0x1fff
        u32((((imm >> 12) & 1) << 31) | (((imm >> 5) & 0x3f) << 25) |
          (rs2 << 20) | (rs1 << 15) | (((imm >> 1) & 0xf) << 8) |
          (((imm >> 11) & 1) << 7) | 0x63)
      }
      def sw(rs2: Int, offset: Int, rs1: Int = 0): Long = {
        val imm = offset & 0xfff
        u32((((imm >> 5) & 0x7f) << 25) | (rs2 << 20) | (rs1 << 15) |
          (2 << 12) | ((imm & 0x1f) << 7) | 0x23)
      }
      def index(pc: Long): Int = ((pc - base) / 4).toInt

      // The branch in slot two invalidates a same-packet WAW. The
      // consumer at word 11 must recover the older, still busy load name.
      val program = Map(
        0 -> lw(5),
        1 -> beq(5, 0, 28),
        2 -> beq(0, 0, 32),
        3 -> addi(5, 0, 99),
        4 -> sw(5, 4),
        8 -> addi(11, 0, 88),
        9 -> stop,
        10 -> addi(8, 0, 42),
        11 -> addi(9, 5, 0),
        12 -> addi(10, 9, 1),
        13 -> stop)

      def reset(): Unit = {
        dut.permitPrivate.foreach(_.poke(false.B))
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
      }
      def feed(words: Map[Int, Long]): Unit = {
        val first = index(value(io.fetchPc))
        for (lane <- 0 until 4) {
          val at = first + lane
          io.fetch(lane).inst.poke(words.getOrElse(at, stop).U)
          io.fetch(lane).error.poke(false.B)
        }
      }

      // loadValue=0 takes the older branch and overrides the already-taken
      // younger branch. A nonzero result leaves the younger target in force.
      // loadFault checks that the older access fault outranks both redirects.
      def run(name: String, loadValue: Long, loadFault: Boolean): Unit = {
        reset()
        val retired = ArrayBuffer.empty[(Int, Int, Long)]
        val issued = ArrayBuffer.empty[Int]
        var requestCycles = 0
        var responseCount = 0
        var repaired = 0
        var redirects = 0
        var correctedAluBeforeAck = false
        var heldAddr = -1L
        var heldMask = -1L
        var heldData = -1L
        var cycle = 0
        while (!high(io.halted) && cycle < 180) {
          cycle += 1
          feed(program)
          val req = high(io.mem.valid)
          val ready = req && requestCycles >= 42
          io.mem.ready.poke(ready.B)
          io.mem.error.poke((loadFault && ready).B)
          io.mem.rdata.poke(loadValue.U)
          if (req) {
            io.mem.addr.expect(0.U)
            io.mem.mask.expect(0.U)
            if (requestCycles == 0) {
              heldAddr = value(io.mem.addr)
              heldMask = value(io.mem.mask)
              heldData = value(io.mem.wdata)
            } else {
              io.mem.addr.expect(heldAddr.U)
              io.mem.mask.expect(heldMask.U)
              io.mem.wdata.expect(heldData.U)
            }
            requestCycles += 1
            if (ready) responseCount += 1
          }
          for (lane <- 0 until 4) {
            val rec = io.retire(lane)
            if (high(rec.valid)) {
              val pc = index(value(rec.pc))
              val rd = value(rec.rd).toInt
              retired += ((pc, rd, if (rd == 0) 0L else value(rec.data)))
            }
            if ((value(dut.events.issueMask) & (1 << lane)) != 0) {
              val pc = index(value(dut.events.issuePc(lane)))
              issued += pc
              if (responseCount == 0 && requestCycles > 0 && pc == 10) correctedAluBeforeAck = true
            }
          }
          if (high(dut.events.repair.get)) repaired += 1
          if (high(dut.events.redirect)) redirects += 1
          dut.clock.step()
        }
        io.halted.expect(true.B)
        assert(requestCycles == 43 && responseCount == 1,
          s"$name delayed request cycles=$requestCycles responses=$responseCount")
        assert(redirects >= 1, s"$name expected an actual fetch redirect")
        assert(repaired == (if (!loadFault && loadValue == 0L) 2 else 1),
          s"$name expected one repair per conditional correction, observed $repaired")
        assert(redirects == repaired)
        assert(correctedAluBeforeAck, s"$name target did not issue before the load response: $issued")
        if (loadFault) {
          io.trap.pc.expect(base.U)
          io.trap.cause.expect(5.U)
          io.trap.tval.expect(0.U)
          assert(retired.isEmpty, s"$name retired $retired")
        } else if (loadValue == 0L) {
          io.trap.pc.expect((base + 36).U)
          io.trap.cause.expect(3.U)
          io.trap.tval.expect(value(io.trap.pc).U)
          assert(retired.toVector == Vector((0, 5, 0L), (1, 0, 0L),
            (8, 11, 88L)), s"$name retired $retired")
        } else {
          io.trap.pc.expect((base + 52).U)
          io.trap.cause.expect(3.U)
          io.trap.tval.expect(value(io.trap.pc).U)
          assert(retired.toVector == Vector((0, 5, loadValue), (1, 0, 0L),
            (2, 0, 0L), (10, 8, 42L), (11, 9, loadValue), (12, 10, loadValue + 1L)),
            s"$name retired $retired")
        }
      }

      run("olderBranchWins", loadValue = 0L, loadFault = false)
      run("youngerRedirectSurvives", loadValue = 41L, loadFault = false)
      run("olderLoadFaultWins", loadValue = 0L, loadFault = true)

      // Establish a pending correction with the load blocked. Then
      // return an older access fault on that very edge, before clocking.
      val simultaneous = Map(0 -> lw(5), 1 -> addi(6, 0, 1), 2 -> addi(7, 6, 0),
        3 -> beq(7, 7, 12), 4 -> sw(7, 4), 6 -> stop)
      reset()
      var collided = false
      var ticks = 0
      while (!high(io.halted) && ticks < 80) {
        feed(simultaneous)
        if (high(dut.events.repair.get)) {
          assert(!collided && high(io.mem.valid))
          io.mem.mask.expect(0.U)
          io.mem.addr.expect(0.U)
          io.mem.ready.poke(true.B)
          io.mem.error.poke(true.B)
          dut.events.repair.get.expect(false.B)
          collided = true
        }
        dut.events.redirect.expect(false.B)
        io.retire(0).valid.expect(false.B)
        dut.clock.step()
        ticks += 1
      }
      assert(collided && high(io.halted))
      io.trap.pc.expect(base.U)
      io.trap.cause.expect(5.U)
      io.trap.tval.expect(0.U)
    }
  }
}
