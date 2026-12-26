// Licensed under the Solderpad Hardware License v 2.1
package scabook.riscv

import chisel3._
import chisel3.simulator.EphemeralSimulator._
import org.scalatest.flatspec.AnyFlatSpec
import scala.collection.mutable.ArrayBuffer

/** Black-box precision checks for the four-wide splice retirement. */
class Splice64PrecisionSpec extends AcrossChecks(DeepWindow.splice64)

abstract class AcrossChecks(config: Window) extends AnyFlatSpec {
  it should "splice a discontinuous JAL target, wrap, preserve WAW, and suppress younger effects" in {
    simulate(new RiscvSpeculative(config)) { dut =>
      val io = dut.io
      val base = 0x80000000L
      val loadValue = 37L
      val stop = 0x00100073L

      def value(x: UInt): Long = x.peek().litValue.toLong
      def high(x: Bool): Boolean = x.peek().litToBoolean
      def u32(x: Int): Long = java.lang.Integer.toUnsignedLong(x)
      def addi(rd: Int, rs1: Int, imm: Int): Long =
        u32(((imm & 0xfff) << 20) | (rs1 << 15) | (rd << 7) | 0x13)
      def lw(rd: Int): Long = u32((2 << 12) | (rd << 7) | 0x03)
      def jal(rd: Int, offset: Int): Long = {
        val imm = offset & 0x1fffff
        u32((((imm >> 20) & 1) << 31) | (((imm >> 1) & 0x3ff) << 21) |
          (((imm >> 11) & 1) << 20) | (((imm >> 12) & 0xff) << 12) |
          (rd << 7) | 0x6f)
      }
      def sw(rs2: Int, offset: Int = 0, rs1: Int = 0): Long = {
        val imm = offset & 0xfff
        u32((((imm >> 5) & 0x7f) << 25) | (rs2 << 20) | (rs1 << 15) |
          (2 << 12) | ((imm & 0x1f) << 7) | 0x23)
      }
      def index(pc: Long): Int = ((pc - base) / 4).toInt

      // Word 0 holds an ordered load. Word 4 is a JAL to word 12, so the
      // target's ready ADDIs can follow the redirecting commit on one edge.
      // Repeated WAW writers and more than 64 instructions exercise ring
      // wrap while the load holds the older prefix. The ecall then fences off
      // its younger store and ADDI.
      val program = (Map(
        0 -> lw(1),
        1 -> addi(5, 0, 10),
        2 -> addi(5, 5, 1),
        3 -> addi(6, 0, 3),
        4 -> jal(0, 32), // target word 12
        12 -> addi(7, 0, 12),
        13 -> addi(7, 7, 1),
        14 -> addi(8, 0, 14),
        80 -> sw(7),
        81 -> addi(9, 0, 99))) ++
        (15 until 79).map(i => i -> addi(10 + (i % 10), 0, i)).toMap +
        (79 -> 0x00000073L)

      dut.permitPrivate.get.poke(false.B)
      dut.load2.foreach { port =>
        port.ready.poke(false.B)
        port.error.poke(false.B)
        port.data.poke(0.U)
      }
      dut.reset.poke(true.B)
      dut.clock.step(2)
      dut.reset.poke(false.B)
      io.byteWindow.poke(false.B)
      io.mem.ready.poke(false.B)
      io.mem.error.poke(false.B)
      io.mem.rdata.poke(loadValue.U)

      def feed(): Unit = {
        val first = index(value(io.fetchPc))
        for (lane <- 0 until 4) {
          val at = first + lane
          io.fetch(lane).inst.poke(program.getOrElse(at, stop).U)
          io.fetch(lane).error.poke(false.B)
        }
      }

      val retired = ArrayBuffer.empty[Int]
      val commitEdges = ArrayBuffer.empty[Vector[Int]]
      val stores = ArrayBuffer.empty[Long]
      var requestCycles = 0
      var loadResponses = 0
      var sawCrossJal = false
      var cycles = 0
      var halted = false
      while (!halted && cycles < 320) {
        cycles += 1
        feed()
        val request = high(io.mem.valid)
        val ready = request && requestCycles >= 45
        io.mem.ready.poke(ready.B)
        io.mem.error.poke(false.B)
        io.mem.rdata.poke(loadValue.U)
        if (request) {
          if (value(io.mem.mask) == 0L) {
            io.mem.addr.expect(0.U)
            requestCycles += 1
            if (ready) loadResponses += 1
          } else stores += value(io.mem.addr)
        }

        val edge = ArrayBuffer.empty[Int]
        for (lane <- 0 until 4 if high(io.retire(lane).valid)) {
          val c = io.retire(lane)
          val at = index(value(c.pc))
          edge += at
          retired += at
          c.inst.expect(program(at).U)
          if (at == 0) {
            c.rd.expect(1.U)
            c.data.expect(loadValue.U)
          }
          if (at == 1) c.data.expect(10.U)
          if (at == 2) c.data.expect(11.U) // younger WAW wins architecturally
          if (at == 13) c.data.expect(13.U)
        }
        val thisEdge = edge.toVector
        if (thisEdge.nonEmpty) {
          assert(thisEdge.size <= 4, s"more than four commits on one edge: $thisEdge")
          if (thisEdge.contains(4) && thisEdge.contains(12)) {
            val jalSlot = thisEdge.indexOf(4)
            val targetSlot = thisEdge.indexOf(12)
            assert(targetSlot == jalSlot + 1,
              s"JAL target must immediately follow it in the ordered commit stream: $thisEdge")
            assert(thisEdge.drop(targetSlot).forall(i => i >= 12 && i < 79),
              s"wrong-path instruction appeared after JAL: $thisEdge")
            sawCrossJal = true
          }
          commitEdges += thisEdge
        }
        halted = high(io.halted)
        dut.clock.step()
      }

      assert(halted, "the target ecall did not halt the core")
      assert(requestCycles == 46 && loadResponses == 1,
        s"held older load handshakes were requestCycles=$requestCycles responses=$loadResponses")
      assert(sawCrossJal, s"no retirement edge crossed JAL word 4 to target word 12: $commitEdges")
      assert(retired.toVector == ((0 to 4) ++ (12 until 79)).toVector,
        s"lost, duplicated or squashed retirement: $retired")
      assert(stores.isEmpty, s"younger store escaped after ecall: $stores")
      io.trap.pc.expect((base + 79 * 4).U)
      io.trap.cause.expect(11.U)
      io.trap.tval.expect(0.U)
    }
  }
}
