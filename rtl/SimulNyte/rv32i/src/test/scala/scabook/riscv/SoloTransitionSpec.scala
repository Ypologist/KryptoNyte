// Licensed under the Solderpad Hardware License v 2.1
package scabook.riscv

import chisel3._
import chisel3.simulator.EphemeralSimulator._
import org.scalatest.flatspec.AnyFlatSpec

class SoloTransitionSpec extends AnyFlatSpec {
  it should "drain the surviving hart across wrap and stop before a delayed store fault" in {
    simulate(new RiscvSimul(2, solo = true)) { dut =>
      val io = dut.io
      val t = dut.threads
      def value(u: UInt): Long = u.peek().litValue.toLong
      def high(b: Bool): Boolean = b.peek().litToBoolean
      val base = 0x80000000L
      // Continually replace x1, including four renames in the same packet.
      def writes(n: Int) = Vector.tabulate(n)(i => ((i + 1) << 20).toLong | 0x93L)
      val store = 0x00102023L // sw x1,0(x0)
      val stop = 0x00100073L
      val programs = Vector(writes(257) ++ Vector(store, store, stop), writes(21) :+ store)
      io.byteWindow.poke(false.B)
      io.mem.ready.poke(true.B)
      io.mem.error.poke(false.B)
      io.mem.rdata.poke(0.U)
      t.active.poke(3.U)
      dut.reset.poke(true.B)
      dut.clock.step(2)
      dut.reset.poke(false.B)
      val retired = Array(0, 0)
      var parked = false
      var run = 0
      var longest = 0
      var attempts = 0
      var cycle = 0
      while (value(t.stopped) == 0 && cycle < 400) {
        cycle += 1
        val h = value(t.fetchHart).toInt
        val word = ((value(io.fetchPc) - base) / 4).toInt
        for (i <- 0 until 4) {
          io.fetch(i).error.poke(false.B)
          io.fetch(i).inst.poke(programs(h).lift(word + i).getOrElse(stop).U)
        }
        val owner = value(t.commitHart).toInt
        val request = high(io.mem.valid)
        val failing = request && owner == 0
        if (request) {
          io.mem.mask.expect(15.U)
          io.mem.addr.expect(0.U)
          io.mem.wdata.expect((if (failing) 257 else 21).U)
          if (failing) {
            assert(parked)
            attempts += 1
          }
        }
        if (attempts > 0 && attempts < 8) assert(failing)
        io.mem.ready.poke((!failing || attempts == 8).B)
        io.mem.error.poke((failing && attempts == 8).B)
        var count = 0
        for (lane <- 0 until 4 if high(io.retire(lane).valid)) {
          val c = io.retire(lane)
          val i = retired(owner)
          assert(count == lane && (!parked || owner == 0))
          c.pc.expect((base + 4 * i).U)
          c.inst.expect(programs(owner)(i).U)
          if (owner == 1 && i == 21) assert(request)
          else {
            assert(i < (if (owner == 0) 257 else 21))
            c.rd.expect(1.U)
            c.data.expect((i + 1).U)
          }
          retired(owner) += 1
          count += 1
        }
        run = if (parked && count == 4) run + 1 else 0
        longest = math.max(longest, run)
        dut.clock.step()
        if (request && owner == 1) {
          assert(!parked && retired(1) == 22)
          parked = true
          t.active.poke(1.U)
        }
      }
      t.stopped.expect(1.U)
      assert(retired.toList == List(257, 22) && longest >= 32 && attempts == 8)
      t.traps(0).pc.expect((base + 4 * 257).U)
      t.traps(0).cause.expect(7.U)
      t.traps(0).tval.expect(0.U)
      io.mem.valid.expect(false.B)
    }
  }
}
