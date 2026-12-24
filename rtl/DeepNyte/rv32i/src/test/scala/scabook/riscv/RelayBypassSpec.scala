// Licensed under the Solderpad Hardware License v 2.1
package scabook.riscv

import chisel3._
import chisel3.simulator.EphemeralSimulator._
import org.scalatest.flatspec.AnyFlatSpec
import scala.collection.mutable.ArrayBuffer

/** Directed architectural check for relay forwarding across scheduled banks. */
class RelayBypassSpec extends BypassChecks(DeepWindow.relay)
class TagBypassSpec extends BypassChecks(DeepWindow.tag)

abstract class BypassChecks(config: Window) extends AnyFlatSpec {
  it should "forward adjacent ALU results and a delayed load into a store" in {
    simulate(new RiscvSpeculative(config)) { dut =>
      val io = dut.io
      val base = 0x80000000L
      val stop = 0x00100073L
      def value(x: UInt): Long = x.peek().litValue.toLong
      def high(x: Bool): Boolean = x.peek().litToBoolean
      def index(pc: Long): Int = ((pc - base) / 4).toInt
      def addi(rd: Int, imm: Int, rs: Int = 0): Long =
        (((imm & 0xfff) << 20) | (rs << 15) | (rd << 7) | 0x13).toLong
      def add(rd: Int, rs1: Int, rs2: Int): Long =
        ((rs2 << 20) | (rs1 << 15) | (rd << 7) | 0x33).toLong
      def lw(rd: Int, offset: Int): Long =
        (((offset & 0xfff) << 20) | (2 << 12) | (rd << 7) | 0x03).toLong
      def sw(rs2: Int, offset: Int): Long = {
        val imm = offset & 0xfff
        (((imm >> 5) << 25) | (rs2 << 20) | (2 << 12) |
          ((imm & 0x1f) << 7) | 0x23).toLong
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
      // The ADD at 5 consumes both age classes on one edge. The load
      // cannot promise a result, even when its address is ready early.
      val program = Vector(
        addi(1, 7), addi(2, 9), add(3, 1, 2), addi(4, 1, 3),
        addi(5, 31), add(6, 1, 5), addi(7, 2, 4), lw(8, 0), sw(8, 4), stop)
      val expected = Vector(7L, 9L, 16L, 17L, 31L, 38L, 19L, 0x13579bdfL)
      val granted = scala.collection.mutable.Map.empty[Int, Int]
      var loadAck = 0
      reset()
      val retired = ArrayBuffer.empty[Int]
      val storeData = ArrayBuffer.empty[Long]
      var loadWait = 0
      var loadResponses = 0
      var cycles = 0
      while (!high(io.halted) && cycles < 180) {
        cycles += 1
        val first = index(value(io.fetchPc))
        for (lane <- 0 until 4) {
          io.fetch(lane).error.poke(false.B)
          io.fetch(lane).inst.poke(program.lift(first + lane).getOrElse(stop).U)
        }
        // Hold the sole load request across several cycles, then answer once.
        val req = high(io.mem.valid)
        val isLoad = req && value(io.mem.mask) == 0L
        val isStore = req && value(io.mem.mask) != 0L
        io.mem.ready.poke((!isLoad || loadWait >= 7).B)
        io.mem.error.poke(false.B)
        io.mem.rdata.poke(0x13579bdfL.U)
        if (isLoad) {
          io.mem.addr.expect(0.U)
          if (loadWait < 7) loadWait += 1 else { loadResponses += 1; loadAck = cycles }
        }
        val grants = value(dut.events.issueMask)
        for (lane <- 0 until 4 if (grants & (1 << lane)) != 0) {
          val pc = index(value(dut.events.issuePc(lane)))
          if (pc < 9) {
            assert(!granted.contains(pc))
            granted(pc) = cycles
          }
        }
        for (lane <- 0 until 4 if high(io.retire(lane).valid)) {
          val c = io.retire(lane)
          val i = index(value(c.pc))
          assert(i >= 0 && i < 9, s"unexpected retire PC index $i")
          retired += i
          if (i < expected.length) {
            c.rd.expect((i + 1).U)
            c.data.expect(expected(i).U)
          }
        }
        if (isStore && high(io.mem.ready)) {
          io.mem.addr.expect(4.U)
          storeData += value(io.mem.wdata)
        }
        dut.clock.step()
      }
      io.halted.expect(true.B)
      assert(loadWait == 7 && loadResponses == 1, s"load handshake counts: wait=$loadWait responses=$loadResponses")
      assert(retired == (0 until 9), s"retirement order: $retired")
      assert(granted(2) == granted(0) + 2 && granted(2) == granted(1) + 2)
      assert(granted(3) == granted(2) + 2 && granted(6) == granted(3) + 2)
      assert(granted(5) == granted(0) + 3 && granted(5) == granted(4) + 2)
      assert(granted(8) > loadAck)
      assert(storeData.toVector == Vector(0x13579bdfL), s"store data: $storeData")
    }
  }
}
