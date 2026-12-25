// Licensed under the Solderpad Hardware License v 2.1
package scabook.riscv

import chisel3._
import chisel3.simulator.EphemeralSimulator._
import org.scalatest.flatspec.AnyFlatSpec
import scala.collection.mutable.ArrayBuffer

class Flow64CapacitySpec extends WindowCapacityChecks(DeepWindow.flow64)
class Pair64CapacitySpec extends WindowCapacityChecks(DeepWindow.pair64)

/** A pending load keeps the entire resident window live through 63 dependent writes. */
abstract class WindowCapacityChecks(config: Window) extends AnyFlatSpec {
  it should "hold 63 load-dependent writers, then wrap and trap precisely" in {
    simulate(new RiscvSpeculative(config)) { dut =>
      val io = dut.io
      val base = 0x80000000L
      val loadValue = 0x12345678L
      val faultIndex = 128
      val stop = 0x00100073L

      def value(x: UInt): Long = x.peek().litValue.toLong
      def high(x: Bool): Boolean = x.peek().litToBoolean
      def addi(rd: Int, imm: Int, rs: Int): Long =
        (((imm & 0xfff) << 20) | (rs << 15) | (rd << 7) | 0x13).toLong
      def lw(rd: Int, offset: Int = 0, rs1: Int = 0): Long =
        (((offset & 0xfff) << 20) | (rs1 << 15) | (2 << 12) | (rd << 7) | 0x03).toLong
      def sw(rs2: Int, offset: Int, rs1: Int = 0): Long = {
        val imm = offset & 0xfff
        (((imm >> 5) << 25) | (rs2 << 20) | (rs1 << 15) | (2 << 12) |
          ((imm & 0x1f) << 7) | 0x23).toLong
      }
      def index(pc: Long): Int = ((pc - base) / 4).toInt

      // The initial 63 writers all wait for x1. After the released load,
      // another 64 writers force the 16-row circular window through a full wrap.
      val program = Vector(lw(1)) ++ Vector.tabulate(127) { n =>
        addi(2 + (n % 30), n + 1, 1)
      } ++ Vector(addi(2, 1, 1), sw(2, 4), stop)

      dut.reset.poke(true.B)
      dut.clock.step(2)
      dut.reset.poke(false.B)
      io.byteWindow.poke(false.B)
      dut.permitPrivate.foreach(_.poke(false.B))
      dut.load2.foreach { port =>
        port.ready.poke(false.B)
        port.error.poke(false.B)
        port.data.poke(0.U)
      }
      io.mem.ready.poke(false.B)
      io.mem.error.poke(false.B)
      io.mem.rdata.poke(loadValue.U)

      def feed(): Unit = {
        val first = index(value(io.fetchPc))
        for (lane <- 0 until 4) {
          val i = first + lane
          io.fetch(lane).inst.poke(program.lift(i).getOrElse(stop).U)
          io.fetch(lane).error.poke((i == faultIndex).B)
        }
      }

      var cycles = 0
      var loadAccepts = 0
      var thresholdReached = false
      while (!thresholdReached && cycles < 160) {
        cycles += 1
        feed()
        if (high(io.mem.valid)) {
          io.mem.addr.expect(0.U)
          io.mem.mask.expect(0.U)
        }
        assert(!high(dut.events.blockedPrf), "names ran out while filling the window")
        assert(!high(io.retire(0).valid), "a retirement passed the blocked load")
        if (value(dut.events.occupiedRows) == 16L && value(dut.events.pending) == 63L &&
            high(dut.events.blockedRob)) {
          thresholdReached = true
          assert(high(io.mem.valid), "the held load request disappeared before response")
          // Keep ready low through this edge. The load retires on the
          // response edge, which must be observed in the ordered log below.
        }
        dut.clock.step()
      }
      assert(thresholdReached, s"did not reach 16 occupied rows with 63 waiters in $cycles cycles")

      val retired = ArrayBuffer.empty[Int]
      val memoryWrites = ArrayBuffer.empty[Long]
      var completed = false
      cycles = 0
      while (!completed && cycles < 500) {
        cycles += 1
        feed()
        io.mem.ready.poke(true.B)
        io.mem.error.poke(false.B)
        if (high(io.mem.valid)) {
          if (value(io.mem.mask) != 0L) memoryWrites += value(io.mem.addr)
          else {
            io.mem.addr.expect(0.U)
            loadAccepts += 1
          }
        }
        for (lane <- 0 until 4 if high(io.retire(lane).valid)) {
          val c = io.retire(lane)
          val i = index(value(c.pc))
          assert(i >= 0 && i < faultIndex, s"unexpected retirement at instruction index $i")
          c.inst.expect(program(i).U)
          val expectedRd = if (i == 0) 1 else 2 + ((i - 1) % 30)
          c.rd.expect(expectedRd.U)
          c.data.expect((loadValue + i).U)
          retired += i
        }
        completed = high(io.halted)
        dut.clock.step()
      }

      assert(completed, "the fetch fault did not halt the core")
      assert(loadAccepts == 1, s"aligned load handshook $loadAccepts times")
      assert(retired.toVector == (0 until faultIndex).toVector,
        s"retirement order mismatch $retired")
      io.trap.pc.expect((base + faultIndex * 4).U)
      io.trap.cause.expect(1.U)
      io.trap.tval.expect((base + faultIndex * 4).U)
      assert(memoryWrites.isEmpty, s"younger store escaped after the fetch fault: $memoryWrites")
    }
  }
}
