// Licensed under the Solderpad Hardware License v 2.1
package scabook.riscv

import chisel3._
import chisel3.simulator.EphemeralSimulator._
import org.scalatest.flatspec.AnyFlatSpec
import scala.collection.mutable.ArrayBuffer

/** Directed black-box checks for optional nonbinding load previews. */
abstract class PreviewChecks(config: Window) extends AnyFlatSpec {
  it should "keep previews subordinate to accepted stores and precise load faults" in {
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
      def add(rd: Int, rs1: Int, rs2: Int): Long =
        u32((rs2 << 20) | (rs1 << 15) | (rd << 7) | 0x33)
      def lw(rd: Int, offset: Int = 0, rs: Int = 0): Long =
        u32(((offset & 0xfff) << 20) | (rs << 15) | (2 << 12) | (rd << 7) | 0x03)
      def sw(rs2: Int, offset: Int = 0, rs1: Int = 0): Long = {
        val imm = offset & 0xfff
        u32((((imm >> 5) & 0x7f) << 25) | (rs2 << 20) | (rs1 << 15) | (2 << 12) |
          ((imm & 0x1f) << 7) | 0x23)
      }
      def reset(): Unit = {
        dut.reset.poke(true.B)
        dut.clock.step(2)
        dut.reset.poke(false.B)
        io.byteWindow.poke(false.B)
        io.mem.ready.poke(true.B)
        io.mem.error.poke(false.B)
        io.mem.rdata.poke(0.U)
        dut.permitPreview.get.poke(true.B)
      }
      def feed(program: Map[Int, Long]): Unit = {
        val first = index(value(io.fetchPc))
        for (lane <- 0 until 4) {
          io.fetch(lane).inst.poke(program.getOrElse(first + lane, stop).U)
          io.fetch(lane).error.poke(false.B)
        }
      }
      def inScratch(addr: Long): Boolean = addr >= 0x80000000L && addr <= 0x803fffffL

      // The aliased LW must see the accepted store's value. Hold the store
      // request so an optional preview cannot get ahead of its binding write.
      val storeThenAlias = Map(0 -> 0x800003b7L, 1 -> addi(1, 37), 2 -> sw(1, 256, 7),
        3 -> lw(2, 256, 7), 4 -> add(3, 2, 0), 5 -> sw(3, 4), 6 -> stop)
      def runStoreAlias(): Unit = {
        reset()
        val stores = ArrayBuffer.empty[(Long, Long)]
        var heldStore = 0
        var acceptedFirstStore = false
        var aliasLoadValue = -1L
        var cycles = 0
        while (!high(io.halted) && cycles < 160) {
          cycles += 1
          feed(storeThenAlias)
          val request = high(io.mem.valid)
          val store = request && value(io.mem.mask) != 0L
          val firstPending = store && !acceptedFirstStore
          io.mem.ready.poke((!firstPending || heldStore >= 32).B)
          io.mem.error.poke(false.B)
          io.mem.rdata.poke((if (acceptedFirstStore) 37L else 0L).U)
          if (firstPending && heldStore < 32) heldStore += 1
          if (request && store && high(io.mem.ready)) {
            stores += ((value(io.mem.addr), value(io.mem.wdata)))
            if (!acceptedFirstStore) acceptedFirstStore = true
          }
          for (r <- io.retire if high(r.valid) && value(r.pc) == base + 12)
            aliasLoadValue = value(r.data)
          if (high(dut.preview.get)) {
            assert(acceptedFirstStore && !firstPending,
              "preview asserted before the delayed store was accepted")
            assert(!request, "preview overlapped a binding memory request")
            if (!request) assert(inScratch(value(io.mem.addr)),
              s"preview address outside scratch: 0x${value(io.mem.addr).toHexString}")
          }
          dut.clock.step()
        }
        io.halted.expect(true.B)
        assert(heldStore == 32, s"store hold cycles: $heldStore")
        assert(aliasLoadValue == 37L, s"aliased load value: $aliasLoadValue")
        assert(stores.toVector == Vector((base + 256, 37L), (4L, 37L)), s"accepted stores: $stores")
        io.trap.pc.expect((base + 24).U)
        io.trap.cause.expect(3.U)
      }

      // A precise error on the older LW must squash both the dependent
      // numerical consumer and the younger store.
      val faultBeforeStore = Map(0 -> lw(1), 1 -> addi(2, 19), 2 -> add(3, 1, 2),
        3 -> sw(3, 8), 4 -> stop)
      def runFault(): Unit = {
        reset()
        val stores = ArrayBuffer.empty[(Long, Long)]
        var delayed = 0
        var loadResponses = 0
        var retired = ArrayBuffer.empty[Int]
        var cycles = 0
        while (!high(io.halted) && cycles < 160) {
          cycles += 1
          feed(faultBeforeStore)
          val request = high(io.mem.valid)
          val load = request && value(io.mem.mask) == 0L
          io.mem.ready.poke((!load || delayed >= 24).B)
          io.mem.error.poke((load && delayed >= 24).B)
          io.mem.rdata.poke(11.U)
          if (load && delayed < 24) delayed += 1
          else if (load) loadResponses += 1
          if (request && !load && high(io.mem.ready))
            stores += ((value(io.mem.addr), value(io.mem.wdata)))
          if (high(dut.preview.get) && !request)
            assert(inScratch(value(io.mem.addr)),
              s"preview address outside scratch: 0x${value(io.mem.addr).toHexString}")
          for (lane <- 0 until 4 if high(io.retire(lane).valid))
            retired += index(value(io.retire(lane).pc))
          dut.clock.step()
        }
        io.halted.expect(true.B)
        assert(delayed == 24 && loadResponses == 1, s"load timing: $delayed/$loadResponses")
        assert(stores.isEmpty, s"younger store escaped precise load fault: $stores")
        assert(retired.isEmpty, s"younger instructions retired after load fault: $retired")
        io.trap.pc.expect(base.U)
        io.trap.cause.expect(5.U)
        io.trap.tval.expect(0.U)
      }

      // Older arithmetic holds the head. Issue the consumer before the
      // binding read. A later access fault must still squash that result.
      def runEarly(permission: Boolean, fail: Boolean, denyData: Boolean): Unit = {
        reset()
        dut.permitPreview.get.poke(permission.B)
        val program = (1 until 13).map(i => i -> addi(6, 1, 6)).toMap ++ Map(
          0 -> 0x800003b7L, 13 -> lw(2, 256, 7), 14 -> addi(3, 1, 2),
          15 -> sw(3, 8), 16 -> stop)
        var reads = 0
        var previews = 0
        var early = false
        var cycles = 0
        val stores = ArrayBuffer.empty[Long]
        val retired = ArrayBuffer.empty[Int]
        while (!high(io.halted) && cycles < 160) {
          cycles += 1
          feed(program)
          val peek = high(dut.preview.get)
          val request = high(io.mem.valid)
          val load = request && value(io.mem.mask) == 0L
          io.mem.error.poke(((fail && load) || (peek && denyData)).B)
          io.mem.rdata.poke((if (peek && denyData) 99 else 37).U)
          if (peek || load) io.mem.addr.expect((base + 256).U)
          if (peek) {
            assert(permission && !request)
            previews += 1
          }
          if (load) reads += 1
          if (request && !load) {
            io.mem.addr.expect(8.U)
            stores += value(io.mem.wdata)
          }
          for (i <- 0 until 4 if (value(dut.events.issueMask) & (1 << i)) != 0)
            if (index(value(dut.events.issuePc(i))) == 14 && reads == 0) early = true
          for (r <- io.retire if high(r.valid)) retired += index(value(r.pc))
          dut.clock.step()
        }
        io.halted.expect(true.B)
        assert(reads == 1 && previews == (if (permission) 1 else 0))
        assert(early == (permission && !denyData))
        assert(retired.toVector == (0 until (if (fail) 13 else 16)).toVector)
        assert(stores.toVector == (if (fail) Vector.empty else Vector(38L)))
        io.trap.pc.expect((base + 4 * (if (fail) 13 else 16)).U)
        io.trap.cause.expect((if (fail) 5 else 3).U)
        if (fail) io.trap.tval.expect((base + 256).U)
      }

      runEarly(permission = true, fail = false, denyData = false)
      runEarly(permission = true, fail = true, denyData = false)
      runEarly(permission = true, fail = false, denyData = true)
      runEarly(permission = false, fail = false, denyData = false)
      runStoreAlias()
      runFault()
    }
  }
}
