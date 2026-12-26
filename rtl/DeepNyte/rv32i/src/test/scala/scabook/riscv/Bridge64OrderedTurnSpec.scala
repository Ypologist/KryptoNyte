// Licensed under the Solderpad Hardware License v 2.1
package scabook.riscv

import chisel3._
import chisel3.simulator.EphemeralSimulator._
import org.scalatest.flatspec.AnyFlatSpec
import scala.collection.mutable.ArrayBuffer

/** An ordered handshake can prepare a successor snapshot, never a second write. */
class Bridge64OrderedTurnSpec extends OrderedTurnChecks(DeepWindow.bridge64)
class Pivot64OrderedTurnSpec extends OrderedTurnChecks(DeepWindow.pivot64)

abstract class OrderedTurnChecks(config: Window) extends AnyFlatSpec {
  it should "turn on a successful end-of-row store and stop on the exact faulting beat" in {
    simulate(new RiscvSpeculative(config)) { dut =>
      val io = dut.io
      val base = 0x80000000L
      def value(x: UInt): Long = x.peek().litValue.toLong
      def high(x: Bool): Boolean = x.peek().litToBoolean
      def index(pc: Long): Int = ((pc - base) / 4).toInt
      def addi(rd: Int, imm: Int): Long = (imm.toLong << 20) | (rd << 7) | 0x13L
      def store(rs: Int): Long = (rs.toLong << 20) | (2 << 12) | (16 << 7) | 0x23L
      val words = Vector(addi(1, 11), addi(2, 22), addi(3, 33),
        store(1), store(2), store(3), 0x00000073L)
      dut.permitPrivate.get.poke(false.B)
      dut.load2.foreach { p =>
        p.ready.poke(false.B)
        p.error.poke(false.B)
        p.data.poke(0.U)
      }
      for (failSecond <- Seq(false, true)) {
        io.byteWindow.poke(false.B)
        io.mem.ready.poke(false.B)
        io.mem.error.poke(false.B)
        io.mem.rdata.poke(0.U)
        dut.reset.poke(true.B)
        dut.clock.step(2)
        dut.reset.poke(false.B)
        val transfers = ArrayBuffer.empty[Int]
        val retired = ArrayBuffer.empty[Int]
        var held = 0
        var reachedNext = false
        for (cycle <- 0 until 140 if !high(io.halted)) {
          val first = index(value(io.fetchPc))
          for (lane <- 0 until 4) {
            io.fetch(lane).inst.poke(words.lift(first + lane).getOrElse(0x00100073L).U)
            io.fetch(lane).error.poke(false.B)
          }
          val grant = value(dut.events.issueMask)
          for (lane <- 0 until 4 if (grant & (1L << lane)) != 0 && transfers.isEmpty) {
            val pc = index(value(dut.events.issuePc(lane)))
            if (pc == 4 || pc == 5) reachedNext = true
          }
          val ready = held >= 20
          io.mem.ready.poke(ready.B)
          io.mem.error.poke((ready && failSecond && transfers.size == 1).B)
          if (high(io.mem.valid)) {
            io.mem.addr.expect(16.U)
            io.mem.mask.expect(15.U)
            io.mem.wdata.expect(((transfers.size + 1) * 11).U)
            if (ready) transfers += cycle else held += 1
          }
          for (lane <- 0 until 4 if high(io.retire(lane).valid)) {
            retired += index(value(io.retire(lane).pc))
          }
          dut.clock.step()
        }
        assert(high(io.halted) && held == 20 && reachedNext)
        val beats = if (failSecond) 2 else 3
        // The second request is on the next clock. A fault acknowledges
        // the transfer but does not commit that instruction or its data.
        assert(transfers.size == beats && transfers.last - transfers.head == beats - 1)
        val trapWord = if (failSecond) 4 else 6
        assert(retired.toVector == (0 until trapWord).toVector)
        io.trap.pc.expect((base + trapWord * 4).U)
        io.trap.cause.expect((if (failSecond) 7 else 11).U)
        io.trap.tval.expect((if (failSecond) 16 else 0).U)
      }
    }
  }
}
