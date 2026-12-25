// Licensed under the Solderpad Hardware License v 2.1
package scabook.riscv

import chisel3._
import chisel3.simulator.EphemeralSimulator._
import org.scalatest.flatspec.AnyFlatSpec
import scala.collection.mutable.ArrayBuffer

/** Directed black-box checks for speculative WB fetch recovery. */
class AheadPrecisionSpec extends SteeringChecks(DeepWindow.ahead)
class RelayPrecisionSpec extends SteeringChecks(DeepWindow.relay)
class TagPrecisionSpec extends SteeringChecks(DeepWindow.tag)

abstract class SteeringChecks(config: Window) extends AnyFlatSpec {
  it should "reuse only the winning WB correction and respect an older fault" in {
    simulate(new RiscvSpeculative(config)) { dut =>
      val io = dut.io
      val base = 0x80000000L
      val stop = 0x00100073L
      def value(x: UInt): Long = x.peek().litValue.toLong
      def high(x: Bool): Boolean = x.peek().litToBoolean
      def u32(x: Int): Long = java.lang.Integer.toUnsignedLong(x)
      def index(pc: Long): Int = ((pc - base) / 4).toInt
      def lw(rd: Int, offset: Int, rs1: Int = 0): Long =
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
      def reset(): Unit = {
        dut.reset.poke(true.B)
        dut.clock.step(2)
        dut.reset.poke(false.B)
        io.byteWindow.poke(false.B)
        io.mem.ready.poke(true.B)
        io.mem.error.poke(false.B)
        io.mem.rdata.poke(0.U)
      }
      def feed(program: Map[Int, Long], badFetch: Set[Int] = Set.empty): Unit = {
        val first = index(value(io.fetchPc))
        for (lane <- 0 until 4) {
          val at = first + lane
          io.fetch(lane).inst.poke(program.getOrElse(at, stop).U)
          io.fetch(lane).error.poke(badFetch(at).B)
        }
      }

      // Indices below are word offsets. Hold an older LW for 40 cycles.
      // Either the speculative address wins at retirement, a delayed
      // older branch changes the destination, or the LW faults first.
      def run(olderBranch: Boolean, loadFault: Boolean): Unit = {
        val program = if (olderBranch) Map(
          0 -> lw(1, 0), 1 -> beq(1, 0, 20), 2 -> beq(0, 0, 12),
          3 -> sw(1, 0), 5 -> sw(1, 4), 6 -> stop)
        else Map(0 -> lw(1, 0), 1 -> beq(0, 0, 12),
          2 -> sw(1, 0), 4 -> stop)
        reset()
        val retired = ArrayBuffer.empty[Int]
        var delayed = 0
        var responses = 0
        var parked = 0
        var reused = 0
        var cycles = 0
        while (!high(io.halted) && cycles < 140) {
          cycles += 1
          feed(program, if (olderBranch) Set(4) else Set(3))
          val request = high(io.mem.valid)
          val ready = delayed >= 40
          io.mem.ready.poke(ready.B)
          io.mem.error.poke((loadFault && request && ready).B)
          if (request) {
            io.mem.addr.expect(0.U)
            io.mem.mask.expect(0.U) // No wrong-path store may even request.
            if (ready) responses += 1 else delayed += 1
          }
          if (high(dut.events.earlyParked.get)) {
            io.fetchPc.expect((base + (if (olderBranch) 20 else 16)).U)
            parked += 1
          }
          if (high(dut.events.earlyUsed.get)) reused += 1
          for (lane <- 0 until 4 if high(io.retire(lane).valid)) {
            retired += index(value(io.retire(lane).pc))
          }
          dut.clock.step()
        }
        io.halted.expect(true.B)
        assert(delayed == 40 && responses == 1 && parked >= 30)
        if (loadFault) {
          io.trap.pc.expect(base.U)
          io.trap.cause.expect(5.U)
          io.trap.tval.expect(0.U)
          assert(retired.isEmpty && reused == 0)
        } else {
          io.trap.pc.expect((base + (if (olderBranch) 24 else 16)).U)
          io.trap.cause.expect(3.U)
          assert(retired.toVector == Vector(0, 1))
          assert(reused == (if (olderBranch) 0 else 1))
        }
      }
      run(olderBranch = false, loadFault = false)
      run(olderBranch = true, loadFault = false)
      run(olderBranch = false, loadFault = true)
    }
  }
}
