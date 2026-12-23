// Licensed under the Solderpad Hardware License v 2.1
package scabook.riscv

import chisel3._
import chisel3.simulator.EphemeralSimulator._
import org.scalatest.flatspec.AnyFlatSpec
import scala.collection.mutable.ArrayBuffer

class FusionPrecisionSpec extends CallPrecisionChecks(false)
class Fusion2PrecisionSpec extends CallPrecisionChecks(true)

abstract class CallPrecisionChecks(split: Boolean) extends AnyFlatSpec {
  it should "preserve both link writes or take a precise exception at the original PC" in {
    simulate(new RiscvSpeculative(DeepWindow.config.copy(
      retimed = true, drain = true, fusion = true, splitTarget = split))) { dut =>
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

      // Store, load and pair share one ROB row. A memory member,
      // including a forwarded load, must end the prefix before the link.
      // Make the two write values distinct and consume BOTH after redirect.
      for (alias <- Seq(true, false)) {
        val words = Vector(0x00002023L, if (alias) 0x00002183L else 0x00402183L,
          0x00000097L, 0x00c080e7L, 0x00102023L, 0x00118233L, stop)
        val data = if (alias) 0L else 41L
        val commits = ArrayBuffer.empty[(Int, Long)]
        val clocks = ArrayBuffer.empty[Int]
        val transfers = ArrayBuffer.empty[(Long, Long)]
        var hit = false
        var delay = 5
        dut.reset.poke(true.B)
        dut.clock.step(2)
        dut.reset.poke(false.B)
        for (c <- 1 to 90 if !high(io.halted)) {
          val pc = ((value(io.fetchPc) - base)/4).toInt
          for (k <- 0 until 4) {
            io.fetch(k).inst.poke(words.lift(pc+k).getOrElse(stop).U)
            io.fetch(k).error.poke(false.B)
          }
          val req = high(io.mem.valid)
          io.mem.ready.poke((!req || delay == 0).B)
          io.mem.error.poke(false.B)
          io.mem.rdata.poke(41.U)
          if (req && delay == 0) {
            transfers += value(io.mem.addr) -> value(io.mem.mask)
            delay = 5
          } else if (req) delay -= 1
          hit ||= high(dut.events.forwarded)
          for (k <- 0 until 4 if high(io.retire(k).valid)) {
            val rec = io.retire(k)
            commits += value(rec.rd).toInt -> (if (value(rec.rd) == 0) 0L else value(rec.data))
            clocks += c
          }
          dut.clock.step()
        }
        io.halted.expect(true.B)
        io.trap.pc.expect((base + 24).U)
        io.trap.cause.expect(3.U)
        assert(hit == alias)
        assert(transfers.toVector == (if (alias) Vector(0L -> 15L)
          else Vector(0L -> 15L, 4L -> 0L)))
        assert(commits.toVector == Vector(0 -> 0L, 3 -> data, 1 -> (base+8),
          1 -> (base+16), 4 -> (base+16+data)))
        assert(clocks(0) < clocks(1) && clocks(1) < clocks(2) && clocks(2) == clocks(3))
        println(s"CALL alias=$alias hit=$hit commit clocks=" + clocks.mkString(","))
      }

      // An older taken branch kills an already decoded pair. Then a JAL
      // starts a packet at +0xffc. Its first pair crosses a *natural*
      // 16-byte boundary but stays in the packet. Check both directions
      // of carry across bit 12 and read both links after recovery.
      val code = Map(
        0 -> 0x00000863L, 4 -> 0x00000097L, 8 -> 0x00c080e7L, 12 -> 0x00202223L,
        16 -> 0x7ed0006fL, // jal x0,+0xfec
        0xffc -> 0x00000297L, 0x1000 -> 0x00d282e7L, 0x1004 -> 0x00202223L,
        0x1008 -> 0x00000097L, 0x100c -> 0x800080e7L,
        0x808 -> 0x00028113L, 0x80c -> 0x00008193L)
      val retired = ArrayBuffer.empty[(Int, Long, Long)]
      val issued = ArrayBuffer.empty[(Int, Int)]
      var epoch = 0
      dut.reset.poke(true.B)
      dut.clock.step(2)
      dut.reset.poke(false.B)
      io.mem.ready.poke(true.B)
      io.mem.error.poke(false.B)
      for (_ <- 0 until 110 if !high(io.halted)) {
        val pc = (value(io.fetchPc) - base).toInt
        for (lane <- 0 until 4) {
          io.fetch(lane).inst.poke(code.getOrElse(pc + 4*lane, stop).U)
          io.fetch(lane).error.poke(false.B)
        }
        io.mem.valid.expect(false.B)
        for (lane <- 0 until 4) {
          val rec = io.retire(lane)
          if (high(rec.valid)) {
            val off = (value(rec.pc) - base).toInt
            val rd = value(rec.rd)
            rec.inst.expect(code(off).U)
            retired += ((off, rd, if (rd == 0) 0L else value(rec.data)))
          }
          if ((value(dut.events.issueMask) & (1 << lane)) != 0)
            issued += ((epoch, (value(dut.events.issuePc(lane)) - base).toInt))
        }
        if (high(dut.events.redirect)) epoch += 1
        dut.clock.step()
      }
      io.halted.expect(true.B)
      io.trap.pc.expect((base + 0x810).U)
      io.trap.cause.expect(3.U)
      // The same PC can have a separate grant along an earlier wrong
      // path whose packet boundary differed. Count each redirect epoch.
      assert(epoch == 3)
      for ((e, pc) <- Seq(0 -> 4, 1 -> 0xffc, 2 -> 0x1008)) {
        assert(issued.contains((e, pc)) && !issued.contains((e, pc+4)))
      }
      assert(retired.toVector == Vector((0, 0L, 0L), (16, 0L, 0L),
        (0xffc, 5L, base+0xffc), (0x1000, 5L, base+0x1004),
        (0x1008, 1L, base+0x1008), (0x100c, 1L, base+0x1010),
        (0x808, 2L, base+0x1004), (0x80c, 3L, base+0x1010)))
    }
  }
}
