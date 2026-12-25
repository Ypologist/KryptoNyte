// Licensed under the Solderpad Hardware License v 2.1
package scabook.riscv

import chisel3._
import chisel3.simulator.EphemeralSimulator._
import org.scalatest.flatspec.AnyFlatSpec
import scala.collection.mutable.ArrayBuffer

class IndexedPrecisionSpec extends AnyFlatSpec {
  it should "retire the ADD once and service its load only at the ordered port" in {
    simulate(new RiscvSpeculative(DeepWindow.config.copy(
      retimed = true, drain = true, indexed = true))) { dut =>
      val io = dut.io
      val base = 0x80000000L
      val stop = 0x00100073L
      def value(x: UInt) = x.peek().litValue.toLong
      def high(x: Bool) = x.peek().litToBoolean
      def run(name: String, different: Boolean = false, misalign: Boolean = false,
              window: Boolean = false, badFetch: Int = -1, busFault: Int = -1,
              restart: Boolean = false, redirect: Boolean = false): Unit = {
        val dest = if (different) 5 else 4
        val index = if (misalign) 6 else 4
        val address = 4L + index
        val incoming = if (misalign) 29L else 77L
        // Older SW [8] = 77. In the next packet ADD x4,x1,x2 and LW rd,0(x4)
        // precede a true consumer and SW [12]. The taken BEQ skips that packet.
        val program = Vector(0x00400093L, (index << 20) | 0x113L, 0x04d00193L,
          if (redirect) 0x00000a63L else 0x00302423L,
          0x00208233L, 0x00022003L | (dest << 7),
          if (different) 0x00520333L else 0x00120313L, 0x00602623L, stop)
        val result = if (different) address + incoming else incoming + 1
        val (end, cause, tval) =
          if (busFault == 0) (3, 7, 8L)
          else if (badFetch >= 0) (badFetch, 1, base + 4*badFetch)
          else if (misalign && !window) (5, 4, address)
          else if (busFault == 1) (5, 5, address)
          else (8, 3, base + 32)
        val committed = ArrayBuffer.empty[Int]
        val edges = ArrayBuffer.empty[Int]
        val grants = ArrayBuffer.empty[Long]
        val writes = ArrayBuffer.empty[Long]
        val accesses = Vector((8L, 15, 77L), (address, 0, 0L), (12L, 15, result))
        var transfers = 0
        var waitLeft = 4
        var clock = 0
        io.byteWindow.poke(window.B)
        dut.reset.poke(true.B)
        dut.clock.step(2)
        dut.reset.poke(false.B)
        while (!high(io.halted) && clock < 100) {
          clock += 1
          val pc = ((value(io.fetchPc) - base)/4).toInt
          for (k <- 0 until 4) {
            io.fetch(k).inst.poke(program.lift(pc+k).getOrElse(stop).U)
            io.fetch(k).error.poke((pc+k == badFetch).B)
          }
          val req = high(io.mem.valid)
          io.mem.ready.poke((!req || waitLeft == 0).B)
          io.mem.error.poke((req && waitLeft == 0 && busFault == transfers).B)
          io.mem.rdata.poke(incoming.U)
          if (req) {
            assert(!redirect && transfers < accesses.size)
            val (addr, mask, data) = accesses(transfers)
            io.mem.addr.expect(addr.U)
            io.mem.mask.expect(mask.U)
            if (mask != 0) io.mem.wdata.expect(data.U)
            if (waitLeft == 0) {
              if (mask != 0 && busFault != transfers) writes += addr
              transfers += 1
              waitLeft = 4
            } else waitLeft -= 1
          } else assert(waitLeft == 4, "lost the held port request")
          for (k <- 0 until 4) {
            if ((value(dut.events.issueMask) & (1 << k)) != 0) grants += value(dut.events.issuePc(k))
            val r = io.retire(k)
            if (high(r.valid)) {
              val i = ((value(r.pc) - base)/4).toInt
              committed += i
              edges += clock
              r.inst.expect(program(i).U)
              val (rd, data) = i match {
                case 0 => (1, 4L)
                case 1 => (2, index.toLong)
                case 2 => (3, 77L)
                case 3 | 7 => (0, 0L)
                case 4 => (4, address)
                case 5 => (dest, incoming)
                case 6 => (6, result)
                case _ => fail(s"unexpected commit at $i")
              }
              r.rd.expect(rd.U)
              if (rd != 0) r.data.expect(data.U)
            }
          }
          if (restart && transfers == 1 && waitLeft == 3) {
            assert(committed.last == 4 && writes.toVector == Vector(8L))
            dut.reset.poke(true.B)
            dut.clock.step(2)
            io.mem.valid.expect(false.B)
            return
          }
          dut.clock.step()
        }
        io.halted.expect(true.B)
        io.trap.pc.expect((base+4*end).U)
        io.trap.cause.expect(cause.U)
        io.trap.tval.expect(tval.U)
        assert(committed.toVector == (0 until (if (redirect) 4 else end)).toVector)
        val wanted = if (redirect) 0 else if (end == 8) 3 else if (busFault == 1) 2 else 1
        assert(transfers == wanted)
        assert(writes.toVector == (if (redirect || busFault == 0) Vector.empty
          else if (end == 8) Vector(8L, 12L) else Vector(8L)))
        if (!redirect && badFetch < 0 && busFault != 0) {
          assert(grants.count(_ == base+16) == 1 && !grants.contains(base+20))
          if (end == 8) assert(edges(4) < edges(5))
        }
        println(f"INDEX $name edges=" + edges.mkString(",") +
          f" halted=$clock pc=0x${base+4*end}%08x cause=$cause tval=0x$tval%08x accesses=$transfers")
        for (_ <- 0 until 3) {
          io.mem.valid.expect(false.B)
          io.retire.foreach(_.valid.expect(false.B))
          dut.clock.step()
        }
      }
      run("reset", restart = true)
      run("same")
      run("distinct", different = true)
      run("misaligned", misalign = true)
      run("window", misalign = true, window = true, different = true)
      run("faultAdd", badFetch = 4)
      run("faultLoad", badFetch = 5)
      run("storeError", busFault = 0)
      run("loadError", busFault = 1)
      run("squash", redirect = true)
    }
  }
}
