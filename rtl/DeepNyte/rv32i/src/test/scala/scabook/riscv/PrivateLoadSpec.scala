// Licensed under the Solderpad Hardware License v 2.1
package scabook.riscv

import chisel3._
import chisel3.simulator.EphemeralSimulator._
import org.scalatest.flatspec.AnyFlatSpec
import scala.collection.mutable.ArrayBuffer

class RapidSpec extends WindowChecks(DeepWindow.rapid)
class RapidPrecisionSpec extends PrivateChecks(DeepWindow.rapid)
class SwiftSpec extends WindowChecks(DeepWindow.swift)
class SwiftPrecisionSpec extends PrivateChecks(DeepWindow.swift)
class PacedSpec extends WindowChecks(DeepWindow.paced)
class PacedPrecisionSpec extends PrivateChecks(DeepWindow.paced)

/** Hold retirement with a true dependency while independent scratchpad
  * operations execute. Check architectural state and actual port traffic.
  */
abstract class PrivateChecks(config: Window) extends AnyFlatSpec {
  it should "respect byte coverage, deny unsafe reads and discard younger results" in {
    simulate(new RiscvSpeculative(config)) { dut =>
      val io = dut.io
      val base = 0x80000000L
      val eb = 0x00100073L
      val ram = base + 256
      def high(b: Bool) = b.peek().litToBoolean
      def n(x: UInt) = x.peek().litValue.toLong
      def addi(d: Int, s: Int, imm: Int): Long =
        ((imm & 4095).toLong << 20) | (s << 15) | (d << 7) | 0x13
      def sw(src: Int, off: Int = 256, f: Int = 2, rs: Int = 1): Long =
        ((off >> 5) << 25) | (src << 20) | (rs << 15) | (f << 12) | ((off & 31) << 7) | 35
      def ld(off: Int = 256, f: Int = 2, rs: Int = 3): Long =
        (off.toLong << 20) | (rs << 15) | (f << 12) | (4 << 7) | 3
      val prefix = Seq(0x800000b7L, addi(2, 0, -127)) ++ Seq.fill(10)(addi(6, 6, 1))
      val delayBase = Seq(addi(3, 1, 0), addi(3, 3, 0))
      val consumer = addi(5, 4, 1)
      final case class Seen(early: Seq[Long], reads: Seq[Long], stores: Seq[Long],
                            retired: Seq[Long], writes: Map[Long, Long],
                            ports: Seq[(Int, Int, Long)])
      def run(tail: Seq[Long], allow: Boolean = true, refuse: Boolean = false,
              deny: Boolean = false, fault: Boolean = false, storeFault: Boolean = false,
              exception: Int = -1, cause: Int = 3, tval: Long = 0L,
              refuseSecond: Boolean = false, denySecond: Boolean = false): Seen = {
        val program = prefix ++ tail :+ eb
        val at = if (exception < 0) program.length - 1 else prefix.size + exception
        dut.reset.poke(true.B)
        dut.permitPrivate.get.poke(allow.B)
        // Isolate the original denial and retry contract on either port.
        dut.load2.foreach { port =>
          port.ready.poke((!refuse && !refuseSecond).B)
          port.error.poke((deny || denySecond).B)
          port.data.poke(0.U)
        }
        io.byteWindow.poke(false.B)
        io.mem.ready.poke(true.B)
        io.mem.error.poke(false.B)
        io.mem.rdata.poke(0.U)
        dut.clock.step(3)
        dut.reset.poke(false.B)
        val early, reads, stores, retired = ArrayBuffer.empty[Long]
        val writes = scala.collection.mutable.Map.empty[Long, Long]
        val ports = ArrayBuffer.empty[(Int, Int, Long)]
        var memory = 0x11223344L
        var ticks = 0
        var blocked = 0
        var held = Option.empty[(Long,Long,Long)]
        while (!high(io.halted) && ticks < 250) {
          ticks += 1
          val pos = ((n(io.fetchPc) - base) / 4).toInt
          for (i <- 0 until 4) {
            io.fetch(i).inst.poke(program.lift(pos+i).getOrElse(eb).U)
            io.fetch(i).error.poke(false.B)
          }
          dut.load2.foreach { port =>
            val addr = n(port.addr)
            if (high(port.valid)) {
              assert(allow && addr >= base && addr < base+0x400000)
              early += addr
              ports += ((ticks, 1, addr))
            }
            port.data.poke((if (addr == ram) memory else 0x55667788L).U)
          }
          val spec = high(dut.privateRead.get)
          val req = high(io.mem.valid)
          val address = n(io.mem.addr)
          val mask = n(io.mem.mask)
          val data = n(io.mem.wdata)
          if (spec) {
            assert(allow && !req && mask == 0 && address >= base && address < base+0x400000)
            early += address
            ports += ((ticks, 0, address))
          }
          val waitPort = req && blocked < 5
          if (waitPort) blocked += 1
          val error = if (spec) deny else req && (if (mask != 0) storeFault else fault)
          io.mem.ready.poke((!waitPort && !(spec && refuse)).B)
          io.mem.error.poke(error.B)
          io.mem.rdata.poke((if (address == ram) memory else 0x55667788L).U)
          held.foreach(x => assert(req && x == ((address,mask,data))))
          held = if (waitPort) Some((address,mask,data)) else None
          if (req && !waitPort) {
            if (mask == 0) reads += address
            else if (!error) {
              stores += address
              if (address == ram) for (j <- 0 until 4 if (mask & (1L << j)) != 0) {
                val field = 255L << (8*j)
                memory = (memory & ~field) | (data & field)
              }
            }
          }
          for (r <- io.retire if high(r.valid)) {
            retired += n(r.pc)
            if (n(r.rd) != 0) writes(n(r.rd)) = n(r.data)
          }
          dut.clock.step()
        }
        assert(ticks < 250 && held.isEmpty)
        io.trap.pc.expect((base + 4*at).U)
        io.trap.cause.expect(cause.U)
        io.trap.tval.expect((if (cause == 3) base + 4*at else tval).U)
        assert(retired.distinct == retired && retired.forall(_ < base + 4*at))
        Seen(early.toVector, reads.toVector, stores.toVector, retired.toVector, writes.toMap, ports.toVector)
      }

      val simple = delayBase ++ Seq(ld(), consumer)
      val fast = run(simple)
      assert(fast.early == Seq(ram) && fast.reads.isEmpty && fast.writes(5) == 0x11223345L)
      for (trial <- Seq(run(simple, allow = false), run(simple, refuse = true),
                         run(simple, deny = true))) {
        assert(trial.reads == Seq(ram) && trial.writes == fast.writes && trial.retired == fast.retired)
      }
      val denied = run(simple :+ sw(5), deny = true, fault = true, exception = 2,
        cause = 5, tval = ram)
      assert(denied.early == Seq(ram) && denied.reads == Seq(ram) && denied.stores.isEmpty)
      assert(!denied.writes.contains(4) && !denied.writes.contains(5))
      if (config.loadPorts == 2) {
        def loads(rs: Int) = Seq(ld(rs = rs), ld(260,2,rs) + (3 << 7), addi(8,7,1))
        if (config.spareRead) {
          // The older dependency train staggers these two grants. Both
          // singleton requests must follow port one, including its veto.
          val staggered = run(loads(1))
          assert(staggered.ports.map(p => (p._2, p._3)) == Seq((1, ram), (1, ram+4)))
          assert(staggered.ports(1)._1 == staggered.ports.head._1 + 1)
          assert(staggered.reads.isEmpty && staggered.writes(4) == 0x11223344L &&
            staggered.writes(8) == 0x55667789L)
          for (retry <- Seq(run(loads(1), refuseSecond = true), run(loads(1), denySecond = true))) {
            assert(retry.ports == staggered.ports && retry.reads == Seq(ram, ram+4))
            assert(retry.retired == staggered.retired && retry.writes == staggered.writes)
          }
        }
        // Align both grants behind a common producer for steering cores.
        // Verify simultaneous port use before perturbing just port one.
        val waitBase = if (config.spareRead)
          Seq(addi(3,1,0)) ++ Seq.fill(7)(addi(3,3,0)) else Seq.empty[Long]
        val pair = waitBase ++ loads(if (config.spareRead) 3 else 1)
        val both = run(pair)
        assert(both.reads.isEmpty && both.early.sorted == Seq(ram,ram+4))
        assert(both.writes(4) == 0x11223344L && both.writes(8) == 0x55667789L)
        if (config.spareRead) {
          assert(both.ports.map(_._1).distinct.size == 1)
          assert(both.ports.map(p => (p._2, p._3)).toSet == Set((0, ram), (1, ram+4)))
        }
        for (retry <- Seq(run(pair, refuseSecond = true), run(pair, denySecond = true))) {
          assert(retry.reads == Seq(ram+4) && retry.retired == both.retired)
          assert(retry.writes == both.writes)
        }
        val trap = run(pair :+ sw(8), denySecond = true, fault = true,
          exception = waitBase.size + 1, cause = 5, tval = ram+4)
        assert(trap.writes(4) == both.writes(4) && trap.retired.length == prefix.size + waitBase.size + 1)
        assert(!trap.writes.contains(7) && !trap.writes.contains(8) && trap.stores.isEmpty)
      }
      val ioLoad = run(Seq(ld(0, 2, 0)))
      assert(ioLoad.early.isEmpty && ioLoad.reads == Seq(0L))

      // A device may return a different value after a write to the same
      // address. An ordered read must actually happen and can also fault.
      val device = Seq(sw(2,0,2,0), ld(0,2,0), consumer)
      val observed = run(device)
      assert(observed.stores == Seq(0L) && observed.reads == Seq(0L))
      assert(observed.early.isEmpty && observed.writes(5) == 0x55667789L)
      val rejected = run(device :+ sw(5), fault = true, exception = 1, cause = 5)
      assert(rejected.stores == Seq(0L) && rejected.reads == Seq(0L))
      assert(!rejected.writes.contains(4) && !rejected.writes.contains(5))
      // Even a same-row store hit is insufficient if the RAM declines
      // the read. A failing head retry must still report the load PC.
      val deniedPair = run(Seq(sw(2),ld(rs=1),consumer,sw(5)), deny = true,
        fault = true, exception = 1, cause = 5, tval = ram)
      assert(deniedPair.stores == Seq(ram) && deniedPair.reads == Seq(ram))
      assert(!deniedPair.writes.contains(4) && !deniedPair.writes.contains(5))


      // Value 0xffffff81 in the pending store. RAM still contains 0x11223344.
      for ((off, fn, expected) <- Seq((256,2,0xffffff81L), (256,0,0xffffff81L),
          (257,4,255L), (258,1,0xffffffffL), (258,5,65535L), (260,2,0x55667788L))) {
        val z = run(Seq(sw(2)) ++ delayBase ++ Seq(ld(off,fn),consumer))
        assert(z.stores == Seq(ram) && z.writes(4) == expected)
        assert(z.writes(5) == ((expected+1) & 0xffffffffL))
        assert(z.early.nonEmpty == config.storeLookup && z.reads.isEmpty == config.storeLookup)
      }
      val partial = run(Seq(sw(2,257,0)) ++ delayBase ++ Seq(ld()))
      assert(partial.early.isEmpty && partial.reads == Seq(ram) && partial.writes(4) == 0x11228144L)
      val two = run(Seq(sw(2),sw(2,257,0)) ++ delayBase ++ Seq(ld()))
      assert(two.early.isEmpty && two.reads == Seq(ram) && two.writes(4) == 0xffff8181L)
      val unknown = run(Seq(sw(6)) ++ delayBase ++ Seq(ld()))
      assert(unknown.early.isEmpty && unknown.writes(4) == 10)
      val oldest = run(Seq(sw(2)) ++ delayBase ++ Seq(ld(),consumer,sw(5)),
        storeFault = true, exception = 0, cause = 7, tval = ram)
      assert(oldest.retired.length == prefix.size && oldest.stores.isEmpty && !oldest.writes.contains(4))

      // Branch skips the load and younger store. The next path reuses x4.
      val redirect = run(Seq(0x00000663L, ld(rs=1), sw(2), addi(4,0,9), consumer))
      assert(redirect.early.nonEmpty && redirect.stores.isEmpty && redirect.reads.isEmpty)
      assert(redirect.writes(4) == 9 && redirect.writes(5) == 10)
      assert(redirect.retired.drop(prefix.size) == Seq(0,3,4).map(i => base+4*(prefix.size+i)))
    }
  }
}

class RapidProductSpec extends ProductPrecisionChecks(DeepWindow.rapid)
class RapidRowSpec extends ProductRowPrecisionChecks(DeepWindow.rapid)
class SwiftProductSpec extends ProductPrecisionChecks(DeepWindow.swift)
class SwiftRowSpec extends ProductRowPrecisionChecks(DeepWindow.swift)
class PacedProductSpec extends ProductPrecisionChecks(DeepWindow.paced)
class PacedRowSpec extends ProductRowPrecisionChecks(DeepWindow.paced)
