// Licensed under the Solderpad Hardware License v 2.1
package scabook.riscv

import chisel3._
import chisel3.simulator.EphemeralSimulator._
import org.scalatest.flatspec.AnyFlatSpec
import scala.collection.mutable.ArrayBuffer

/** Directed black-box checks for control flow issued behind an older memory op. */
abstract class BranchFlightChecks(config: Window) extends AnyFlatSpec {
  it should "preserve precise control flow behind a held load" in {
    simulate(new RiscvSpeculative(config)) { dut =>
      val io = dut.io
      val base = 0x80000000L
      val stop = 0x00100073L
      def value(x: UInt): Long = x.peek().litValue.toLong
      def high(x: Bool): Boolean = x.peek().litToBoolean
      def u32(x: Int): Long = java.lang.Integer.toUnsignedLong(x)
      def index(pc: Long): Int = ((pc - base) / 4).toInt
      def addi(rd: Int, imm: Int, rs: Int = 0): Long =
        u32(((imm & 0xfff) << 20) | (rs << 15) | (rd << 7) | 0x13)
      def lw(rd: Int, offset: Int = 0): Long =
        u32(((offset & 0xfff) << 20) | (2 << 12) | (rd << 7) | 0x03)
      def sw(rs2: Int, offset: Int, rs1: Int = 0): Long = {
        val imm = offset & 0xfff
        u32((((imm >> 5) & 0x7f) << 25) | (rs2 << 20) | (rs1 << 15) |
          (2 << 12) | ((imm & 0x1f) << 7) | 0x23)
      }
      def jal(rd: Int, offset: Int): Long = {
        val imm = offset & 0x1fffff
        val enc = ((((imm >> 20) & 1) << 31) | (((imm >> 1) & 0x3ff) << 21) |
          (((imm >> 11) & 1) << 20) | (((imm >> 12) & 0xff) << 12) |
          (rd << 7) | 0x6f)
        u32(enc)
      }
      def beq(rs1: Int, rs2: Int, offset: Int): Long = {
        val imm = offset & 0x1fff
        u32((((imm >> 12) & 1) << 31) | (((imm >> 5) & 0x3f) << 25) |
          (rs2 << 20) | (rs1 << 15) | (((imm >> 1) & 0xf) << 8) |
          (((imm >> 11) & 1) << 7) | 0x63)
      }
      def reset(): Unit = {
        dut.permitPreview.foreach(_.poke(true.B))
        dut.reset.poke(true.B)
        dut.clock.step(2)
        dut.reset.poke(false.B)
        io.byteWindow.poke(false.B)
        io.mem.ready.poke(true.B)
        io.mem.error.poke(false.B)
        io.mem.rdata.poke(0x12345678L.U)
      }
      def feed(program: Map[Int, Long]): Unit = {
        val first = index(value(io.fetchPc))
        for (lane <- 0 until 4) {
          io.fetch(lane).inst.poke(program.getOrElse(first + lane, stop).U)
          io.fetch(lane).error.poke(false.B)
        }
      }

      // Two JALs independently redirect to a taken branch. Each fall-through
      // contains nested control flow and stores. The second target overwrites
      // x5, which the final store must observe after x5 was written by JAL.
      val chain = Map(
        0 -> lw(1), 1 -> addi(2, 9), 2 -> jal(5, (10 - 2) * 4),
        3 -> sw(1, 12), 4 -> jal(6, (16 - 4) * 4),
        10 -> jal(6, (20 - 10) * 4), 11 -> sw(2, 16),
        20 -> beq(0, 0, (28 - 20) * 4), 21 -> jal(7, (24 - 21) * 4),
        22 -> sw(7, 20), 28 -> addi(5, 77), 29 -> sw(5, 4), 30 -> stop)
      // The branch immediately behind the load is older than the nested JALs.
      val olderRedirect = Map(
        0 -> lw(1), 1 -> beq(0, 0, (40 - 1) * 4),
        2 -> jal(5, (10 - 2) * 4), 3 -> sw(1, 12),
        10 -> jal(6, (20 - 10) * 4), 11 -> sw(5, 16),
        20 -> beq(0, 0, (28 - 20) * 4), 21 -> sw(6, 20),
        40 -> addi(3, 31), 41 -> sw(3, 8), 42 -> stop)

      def run(program: Map[Int, Long], expected: Vector[Int], expectedStores: Vector[(Long, Long)],
              faultLoad: Boolean, expectSecondJalIssued: Boolean): Unit = {
        reset()
        val retired = ArrayBuffer.empty[Int]
        val stores = ArrayBuffer.empty[(Long, Long)]
        val heldIssuePcs = scala.collection.mutable.Set.empty[Int]
        var delayed = 0
        var loadResponses = 0
        var cycles = 0
        while (!high(io.halted) && cycles < 220) {
          cycles += 1
          feed(program)
          val request = high(io.mem.valid)
          val isLoad = request && value(io.mem.mask) == 0L
          val isStore = request && value(io.mem.mask) != 0L
          io.mem.ready.poke((!isLoad || delayed >= 20).B)
          io.mem.error.poke((faultLoad && isLoad && delayed >= 20).B)
          io.mem.rdata.poke(0x12345678L.U)
          if (isLoad) {
            io.mem.addr.expect(0.U)
            io.mem.mask.expect(0.U)
            if (delayed < 20) delayed += 1 else loadResponses += 1
          }
          if (request && isStore && high(io.mem.ready)) {
            stores += ((value(io.mem.addr), value(io.mem.wdata)))
          }
          if (loadResponses == 0) {
            val mask = value(dut.events.issueMask)
            for (lane <- 0 until 4 if (mask & (1 << lane)) != 0) {
              val pc = index(value(dut.events.issuePc(lane)))
              heldIssuePcs += pc
            }
          }
          for (lane <- 0 until 4 if high(io.retire(lane).valid)) {
            val c = io.retire(lane)
            val pc = index(value(c.pc))
            retired += pc
            assert(program.contains(pc), s"retired unmapped instruction at $pc")
            c.inst.expect(program(pc).U)
          }
          dut.clock.step()
        }
        io.halted.expect(true.B)
        assert(delayed == 20, s"load wait cycles: $delayed")
        assert(loadResponses == 1, s"load responses: $loadResponses")
        assert(retired.toVector == expected, s"retirement PCs: $retired")
        assert(stores.toVector == expectedStores, s"accepted stores: $stores")
        if (expectSecondJalIssued)
          assert(heldIssuePcs(10), s"second-block JAL at PC 10 did not issue before load response: $heldIssuePcs")
        if (faultLoad) {
          io.trap.pc.expect(base.U)
          io.trap.cause.expect(5.U)
          io.trap.tval.expect(0.U)
        } else {
          val trapPc = expected.last + 1
          io.trap.pc.expect((base + trapPc * 4L).U)
          io.trap.cause.expect(3.U)
        }
      }

      run(chain, Vector(0, 1, 2, 10, 20, 28, 29), Vector((4L, 77L)),
        faultLoad = false, expectSecondJalIssued = true)
      run(olderRedirect, Vector(0, 1, 40, 41), Vector((8L, 31L)),
        faultLoad = false, expectSecondJalIssued = false)
      run(chain, Vector.empty, Vector.empty, faultLoad = true, expectSecondJalIssued = true)

      // Each call puts its normal link on the stack. Overwriting x1
      // makes two successive returns mispredict, with a poison store
      // at both stale destinations. Keep x4 live across both recoveries.
      reset()
      val stale = Map(0 -> 0x217L, 1 -> jal(1, 28), 2 -> sw(1, 16),
        8 -> addi(1, 64, 4), 9 -> 0x8067L, 16 -> jal(1, 32), 17 -> sw(1, 20),
        24 -> addi(1, 128, 4), 25 -> 0x8067L,
        32 -> addi(3, 7), 33 -> sw(3, 4), 34 -> stop)
      val path = ArrayBuffer.empty[Int]
      var wrong = 0
      var accepted = 0
      var edges = 0
      while (!high(io.halted) && edges < 180) {
        feed(stale)
        if (high(dut.events.rasWrong.get)) wrong += 1
        for (r <- io.retire if high(r.valid)) path += index(value(r.pc))
        if (high(io.mem.valid)) {
          io.mem.addr.expect(4.U)
          io.mem.mask.expect(15.U)
          io.mem.wdata.expect(7.U)
          accepted += 1
        }
        edges += 1
        dut.clock.step()
      }
      io.halted.expect(true.B)
      io.trap.pc.expect((base + 136).U)
      assert(accepted == 1 && wrong == 2)
      assert(path.toVector == Vector(0, 1, 8, 9, 16, 24, 25, 32, 33))

      if (config.routes > 0) {
        // Three distinct nonsequential packet starts (different route slots).
        // The last branch reverses direction once the loop counter reaches 0.
        reset()
        val loop = Map(0 -> addi(1, 24), 1 -> jal(0, 28),
          8 -> jal(0, 32), 9 -> sw(1, 16), 16 -> jal(0, 32), 17 -> sw(1, 20),
          24 -> addi(1, -1, 1), 25 -> (beq(1, 0, -68) | (1L << 12)),
          26 -> sw(1, 4), 27 -> stop)
        val fetches = ArrayBuffer.empty[Int]
        val committed = ArrayBuffer.empty[Int]
        var stores = 0
        while (fetches.size < 700 && !high(io.halted)) {
          fetches += index(value(io.fetchPc))
          feed(loop)
          for (r <- io.retire if high(r.valid)) committed += index(value(r.pc))
          if (high(io.mem.valid)) {
            io.mem.addr.expect(4.U)
            io.mem.mask.expect(15.U)
            io.mem.wdata.expect(0.U)
            stores += 1
          }
          dut.clock.step()
        }
        io.halted.expect(true.B)
        io.trap.pc.expect((base + 108).U)
        io.trap.cause.expect(3.U)
        assert(stores == 1)
        assert(committed.toVector == Vector(0, 1) ++ Vector.fill(24)(Vector(8, 16, 24, 25)).flatten :+ 26)
        assert(fetches.sliding(3).count(_.toVector == Vector(8, 16, 24)) >= 2,
          "successive taken packet starts were never chained")
      }
    }
  }
}
