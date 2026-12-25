// Licensed under the Solderpad Hardware License v 2.1
package scabook.riscv

import chisel3._
import chisel3.simulator.EphemeralSimulator._
import org.scalatest.flatspec.AnyFlatSpec
import scala.collection.mutable.ArrayBuffer

/** Directed isolation checks for the four-context simulator. */
class IsolationSpec extends IsolationChecks(false)
class SoloIsolationSpec extends IsolationChecks(true)

abstract class IsolationChecks(solo: Boolean) extends AnyFlatSpec {
  private val base = 0x80000000L
  private val stop = 0x00100073L
  private val illegal = 0xffffffffL
  private val nop = 0x00000013L
  private val sw = 0x00102023L       // sw x1,0(x0)
  private val lw = 0x00002103L       // lw x2,0(x0)

  it should "isolate four streams, faults, redirects, and a delayed shared bus" in {
    simulate(new RiscvSimul(4, solo)) { dut =>
      val io = dut.io
      val threads = dut.threads
      def high(x: Bool): Boolean = x.peek().litToBoolean
      def value(x: UInt): Long = x.peek().litValue.toLong
      def ix(pc: Long): Int = ((pc - base) / 4).toInt
      val programs = Array(
        // Hart 0's delayed older store faults. Its younger load and store die.
        Vector(0x00b00093L, sw, lw, sw, stop),
        // Hart 1 redirects over a store, then stores and reloads its own private word.
        Vector(0x01600093L, 0x00000463L, sw, sw, lw, stop),
        // Hart 2 runs through hart 0's trap and stores a distinct value at 0.
        Vector(0x02100093L, sw, lw, stop),
        // Hart 3 faults in fetch while the other contexts continue.
        Vector(nop, 0x00700113L, stop))
      val committed = Array.fill(4)(ArrayBuffer.empty[Int])
      val writes = Array.fill(4)(ArrayBuffer.empty[(Int, Long)])
      val stores = ArrayBuffer.empty[(Long, Long, Int)]
      val requests = ArrayBuffer.empty[(Long, Long, Long, Int)]
      val redirects = ArrayBuffer.empty[(Int, Long)]
      val memory = Array.fill[Long](4)(0L)
      var waiting = Option.empty[(Long, Long, Long, Int)]
      var waitCycles = 0
      var mixedIssue = false
      var disjointMasks = true
      val lost = Array.fill(4, 6)(0)
      var overlap = false

      io.byteWindow.poke(false.B)
      threads.active.poke(15.U)
      dut.reset.poke(true.B)
      dut.clock.step(2)
      dut.reset.poke(false.B)
      io.mem.ready.poke(false.B)
      io.mem.error.poke(false.B)
      io.mem.rdata.poke(0x51.U)

      var cycle = 0
      var didReset = false
      while (value(threads.stopped) != 15 && cycle < 900) {
        val fh = value(threads.fetchHart).toInt
        val pc = value(io.fetchPc)
        val at = ix(pc)
        for (lane <- 0 until 4) {
          io.fetch(lane).inst.poke(programs(fh).lift(at + lane).getOrElse(illegal).U)
          io.fetch(lane).error.poke((fh == 3 && at + lane == 1).B)
        }

        val req = high(io.mem.valid)
        val bits = (value(io.mem.addr), value(io.mem.mask), value(io.mem.wdata))
        val tag = value(threads.commitHart).toInt
        val bus = (bits._1, bits._2, bits._3, tag)
        if (waiting.nonEmpty) {
          assert(req, "request withdrawn before an answer")
          assert(waiting.contains(bus), "shared memory request or hart tag changed during wait")
          waitCycles += 1
        }
        // Delay hart 0's older store until its tagged request is accepted.
        val delay = req && bits._2 != 0 && tag == 0 && waitCycles < 7
        io.mem.ready.poke((!delay).B)
        io.mem.error.poke((req && !delay && bits._2 != 0 && tag == 0).B)
        io.mem.rdata.poke(memory(tag).U)
        if (req) {
          if (delay) waiting = Some(bus)
          else {
            if (bits._2 != 0 && tag != 0) {
              stores += ((bits._1, bits._3, tag))
              memory(tag) = bits._3
            }
            requests += ((bits._1, bits._2, bits._3, tag))
            waiting = None
          }
        }

        val masks = (0 until 4).map(h => value(threads.issue(h)).toInt)
        for (a <- masks.indices; b <- a + 1 until masks.size)
          if ((masks(a) & masks(b)) != 0) disjointMasks = false
        if (masks.count(_ != 0) > 1) mixedIssue = true
        // A persistent request cannot lose four successive service turns.
        // A memory wait consumes no new retirement turn.
        for (h <- 0 until 4) {
          val denied = value(threads.denied(h)).toInt
          val demands = (0 until 4).map(i => (denied & (1 << i)) != 0) ++ Seq(
            (value(threads.fetchWait) & (1 << h)) != 0,
            (value(threads.commitWait) & (1 << h)) != 0)
          for (i <- demands.indices) {
            if (!demands(i)) lost(h)(i) = 0
            else if (i != 5 || !delay) lost(h)(i) += 1
            assert(lost(h)(i) < 4, s"hart $h starved on resource $i")
          }
        }
        val redirect = value(threads.redirect).toInt
        if (redirect != 0) redirects += redirect -> cycle.toLong
        val ch = value(threads.commitHart).toInt
        val pcIndices = ArrayBuffer.empty[Int]
        var gap = false
        for (lane <- 0 until 4) {
          val wb = io.retire(lane)
          if (high(wb.valid)) {
            assert(!gap, "retirement slots must be a packed prefix")
            val n = ix(value(wb.pc))
            committed(ch) += n
            pcIndices += n
            if (value(wb.rd) != 0) writes(ch) += value(wb.rd).toInt -> value(wb.data)
          } else gap = true
        }
        val stopped = value(threads.stopped)
        if ((stopped & 1) != 0 && ch != 0 && pcIndices.nonEmpty) overlap = true
        if (didReset) {
          val busState = if (!req) "-" else if (delay) "wait" else if (tag == 0) "error" else "ack"
          val stream = if (pcIndices.isEmpty) "-" else s"h$ch:" + pcIndices.mkString(",")
          println(s"SMT cycle=${cycle-7} masks=${masks.mkString(",")} commit=$stream " +
            s"bus=$busState redirect=$redirect stopped=$stopped")
        }
        dut.clock.step()
        cycle += 1
        if (cycle == 8 && !didReset) {
          // Interrupt live work, verify global state clears, then let every
          // context restart from the shared reset vector.
          dut.reset.poke(true.B)
          dut.clock.step(2)
          threads.stopped.expect(0.U)
          for (h <- 0 until 4) threads.traps(h).cause.expect(0.U)
          assert(value(io.fetchPc) == base)
          dut.reset.poke(false.B)
          waiting = None
          waitCycles = 0
          java.util.Arrays.fill(memory, 0L)
          requests.clear()
          stores.clear()
          redirects.clear()
          mixedIssue = false
          disjointMasks = true
          lost.foreach(a => java.util.Arrays.fill(a, 0))
          overlap = false
          for (h <- 0 until 4) { committed(h).clear(); writes(h).clear() }
          didReset = true
        }
      }

      assert(cycle < 900, "finite programs failed to drain")
      assert(disjointMasks, "one instruction lane was issued by two harts")
      assert(mixedIssue, "never observed simultaneous issue from different harts")
      assert(redirects.map(_._1).toSeq == Seq(2), "only hart 1 redirects, exactly once")
      assert(overlap, "a surviving hart must retire after hart 0 stops")
      assert(requests.count(_._4 == 0) == 1, "hart 0 must not access the bus after its fault")
      assert(!requests.exists(_._4 == 3), "fetch fault must suppress all data requests")
      assert(waitCycles >= 6, "delayed store did not remain backpressured")
      assert(committed(0).toSeq == Seq(0), "faulting hart retired past its store fault")
      assert(committed(1).toSeq == Seq(0, 1, 3, 4), "hart 1 stream order or branch squash failed")
      assert(committed(2).toSeq == Seq(0, 1, 2), "hart 2 did not progress through hart 0's trap")
      assert(committed(3).toSeq == Seq(0), "hart 3 retired its faulting fetch")
      for (h <- 0 until 4)
        threads.traps(h).pc.expect((base + (if (h == 1) 20 else if (h == 2) 12 else 4)).U)
      threads.traps(0).cause.expect(7.U)
      threads.traps(0).tval.expect(0.U)
      threads.traps(1).cause.expect(3.U)
      threads.traps(1).tval.expect((base + 20).U)
      threads.traps(2).cause.expect(3.U)
      threads.traps(2).tval.expect((base + 12).U)
      threads.traps(3).cause.expect(1.U)
      threads.traps(3).tval.expect((base + 4).U)
      assert(stores.count(_._1 == 0L) == 2 && stores.map(_._3).toSet == Set(1, 2),
        "fault or wrong-path store escaped, or a hart tag was lost")
      assert(stores.exists(_._2 == 0x16L) && stores.exists(_._2 == 0x21L),
        "same numeric address did not retain per-hart store data")
      assert(writes(1).contains(2 -> 0x16L) && writes(2).contains(2 -> 0x21L),
        "loads did not read each hart's private value at the shared numeric address")
      for (_ <- 0 until 3) {
        io.mem.valid.expect(false.B)
        io.retire.foreach(_.valid.expect(false.B))
        dut.clock.step()
      }

      assert(didReset, "mid-flight reset was not exercised")
      for (h <- 0 until 4) threads.issue(h).expect(0.U)
    }
  }
}
