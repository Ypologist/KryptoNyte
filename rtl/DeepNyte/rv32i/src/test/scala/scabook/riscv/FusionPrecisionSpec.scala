// Licensed under the Solderpad Hardware License v 2.1
package scabook.riscv

import chisel3._
import chisel3.simulator.EphemeralSimulator._
import org.scalatest.flatspec.AnyFlatSpec
import scala.collection.mutable.ArrayBuffer

class FusionPrecisionSpec extends AnyFlatSpec {
  it should "preserve both link writes or take a precise exception at the original PC" in {
    simulate(new RiscvSpeculative(DeepWindow.config.copy(
      retimed = true, drain = true, fusion = true))) { dut =>
      val io = dut.io
      val base = 0x80000000L
      val stop = 0x00100073L
      def value(x: UInt) = x.peek().litValue.toLong
      def high(x: Bool) = x.peek().litToBoolean
      def run(name: String, rd: Int, imm: Int, badFetch: Int = -1, busError: Boolean = false,
              illegal: Boolean = false, restart: Boolean = false): Unit = {
        val u = (rd << 7) | 0x17 // auipc link,0 at PC +8
        val j = (imm << 20) | (rd << 15) | (rd << 7) | 0x67 | (if (illegal) 0x1000 else 0)
        val program = Vector(0x00700113L, 0x00202023L, u.toLong, j.toLong, 0x00202223L,
          ((rd << 15) | 0x00100193).toLong, stop)
        val target = base + 8 + (imm & ~1)
        val (fault, cause, tval) =
          if (busError) (1, 7, 0L)
          else if (badFetch >= 0) (badFetch, 1, base + 4*badFetch)
          else if (illegal) (3, 2, j.toLong)
          else if ((imm & 2) != 0) (3, 0, target)
          else (6, 3, base + 24)
        val folded = badFetch != 2 && badFetch != 3 && !illegal && (imm & 2) == 0
        val expected = (0 until fault).filterNot(_ == 4)
        val indices = ArrayBuffer.empty[Int]
        val edges = ArrayBuffer.empty[Int]
        val grants = ArrayBuffer.empty[Long]
        var stores = 0
        var delay = 6
        var cycle = 0
        io.byteWindow.poke(false.B)
        dut.reset.poke(true.B)
        dut.clock.step(2)
        dut.reset.poke(false.B)
        while (!high(io.halted) && cycle < 125) {
          cycle += 1
          val pc = ((value(io.fetchPc) - base) / 4).toInt
          for (k <- 0 until 4) {
            io.fetch(k).inst.poke(program.lift(pc+k).getOrElse(stop).U)
            io.fetch(k).error.poke((pc+k == badFetch).B)
          }
          val req = high(io.mem.valid)
          io.mem.ready.poke((!req || delay == 0).B)
          io.mem.error.poke((busError && req && delay == 0).B)
          io.mem.rdata.poke(0.U)
          if (req) {
            io.mem.addr.expect(0.U)
            io.mem.mask.expect(15.U)
            io.mem.wdata.expect(7.U)
            if (delay == 0) {
              if (!busError) stores += 1
            } else delay -= 1
          }
          for (k <- 0 until 4) {
            if ((value(dut.events.issueMask) & (1 << k)) != 0) grants += value(dut.events.issuePc(k))
            val rec = io.retire(k)
            if (high(rec.valid)) {
              val i = ((value(rec.pc) - base) / 4).toInt
              indices += i
              edges += cycle
              rec.inst.expect(program(i).U)
              val (r, data) = i match {
                case 0 => (2, 7L)
                case 1 => (0, 0L)
                case 2 => (rd, base+8)
                case 3 => (rd, base+16)
                case 5 => (3, base+17)
                case _ => fail(s"$name unexpected retirement $i")
              }
              rec.rd.expect(r.U)
              if (r != 0) rec.data.expect(data.U)
              println(f"CALL $name c=$cycle slot=$k pc=0x${base+4*i}%08x x$r=0x$data%08x")
            }
          }
          if (restart && req) {
            // Reset an in-flight pair behind a blocked store. Repeat from entry.
            dut.reset.poke(true.B)
            dut.clock.step(2)
            dut.reset.poke(false.B)
            assert(stores == 0)
            return
          }
          dut.clock.step()
        }
        io.halted.expect(true.B)
        io.trap.pc.expect((base + 4*fault).U)
        io.trap.cause.expect(cause.U)
        io.trap.tval.expect(tval.U)
        assert(indices.toVector == expected && delay == 0 && stores == (if (busError) 0 else 1))
        if (!busError && badFetch != 2) {
          assert(grants.contains(base+8))
          assert(grants.contains(base+12) == !folded)
          if (folded) assert(edges(2) == edges(3))
        }
        println(f"CALL $name halted=$cycle faultPc=0x${base+4*fault}%08x cause=$cause tval=0x$tval%08x")
        for (_ <- 0 until 3) {
          io.mem.valid.expect(false.B)
          io.retire.foreach(_.valid.expect(false.B))
          dut.clock.step()
        }
      }
      run("reset", 1, 13, restart = true)
      run("aligned", 1, 13)
      run("alternate", 5, 12)
      run("misaligned", 1, 15)
      run("misaligned5", 5, 14)
      run("faultUpper", 1, 13, badFetch = 2)
      run("faultJalr", 5, 13, badFetch = 3)
      run("faultTarget", 1, 13, badFetch = 5)
      run("olderStoreFault", 5, 13, busError = true)
      run("illegalFunction", 1, 13, illegal = true)
    }
  }
}
