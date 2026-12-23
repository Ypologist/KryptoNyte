// Licensed under the Solderpad Hardware License v 2.1
package scabook.riscv

import chisel3._
import chisel3.simulator.EphemeralSimulator._
import org.scalatest.flatspec.AnyFlatSpec
import scala.collection.mutable.ArrayBuffer

/** Black-box precision and recovery checks for the speculative core. */
class SpeculationSpec extends WindowChecks(Window())

abstract class WindowChecks(config: Window) extends AnyFlatSpec {
  private val base = 0x80000000L
  private val stop = 0x00100073L
  private val illegal = 0xffffffffL
  private val load = 0x00002083L       // lw x1,0(x0)
  private val store = 0x00102023L      // sw x1,0(x0)

  it should "retire only precise prefixes, recover redirects, and keep issuing independent work" in {
    simulate(new RiscvSpeculative(config)) { dut =>
      val io = dut.io
      val width = io.retire.length
      assert(width == config.width)

      def high(x: Bool): Boolean = x.peek().litToBoolean
      def value(x: UInt): Long = x.peek().litValue.toLong
      def index(pc: Long): Int = ((pc - base) / 4).toInt

      final case class Outcome(
        committed: Vector[Int],
        writes: Vector[(Int, Long)],
        requests: Vector[(Long, Long)],
        stores: Vector[Long],
        issueWhileWaiting: Boolean
      )

      /** Run one finite program and check its terminal precise trap. `errorAt`
        * identifies the zero-based accepted request whose transfer errors;
        * `wrongPath` contains instructions killed by an older redirect.
        */
      def run(
        program: Seq[Long],
        faultAt: Int,
        cause: Int,
        tval: Long,
        errorAt: Int = -1,
        fetchErrorAt: Int = -1,
        wrongPath: Set[Int] = Set.empty,
        requestDelay: Int = 0,
        orderedConsumers: Int = 0,
        requirePrfStall: Boolean = false,
        requireRobStall: Boolean = false,
        data: Long = 41L,
        watchWaitIssue: Boolean = false,
        forbiddenAddresses: Set[Long] = Set.empty
      ): Outcome = {
        val committed = ArrayBuffer.empty[Int]
        val writes = ArrayBuffer.empty[(Int, Long)]
        val requests = ArrayBuffer.empty[(Long, Long)]
        val stores = ArrayBuffer.empty[Long]
        var issueWhileWaiting = false
        var pending = Option.empty[(Long, Long, Long)]
        var delay = requestDelay
        var outstanding = 0L
        var prfStalls = 0
        var robStalls = 0
        val grants = Array.fill(width)(ArrayBuffer.empty[Int])

        io.byteWindow.poke(false.B)
        dut.reset.poke(true.B)
        dut.clock.step(2)
        dut.reset.poke(false.B)

        var cycle = 0
        while (!high(io.halted) && cycle < 900) {
          val fetchBase = index(value(io.fetchPc))
          for (lane <- 0 until width) {
            val pcIndex = fetchBase + lane
            io.fetch(lane).inst.poke(program.lift(pcIndex).getOrElse(illegal).U)
            io.fetch(lane).error.poke((pcIndex == fetchErrorAt).B)
          }

          val req = high(io.mem.valid)
          val accepted = req && delay == 0
          io.mem.ready.poke((!req || delay == 0).B)
          io.mem.error.poke((accepted && requests.size == errorAt).B)
          io.mem.rdata.poke(data.U)
          val bits = (value(io.mem.addr), value(io.mem.mask), value(io.mem.wdata))
          assert(pending.isEmpty || (req && pending.contains(bits)),
            "memory request changed while the port was stalled")
          pending = None
          if (req) {
            assert(!forbiddenAddresses(bits._1), s"wrong-path request at 0x${bits._1.toHexString}")
            if (delay > 0) {
              pending = Some(bits)
              if (watchWaitIssue && value(io.issued) > 0) issueWhileWaiting = true
              delay -= 1
            } else {
              val faultingRequest = requests.size == errorAt
              requests += bits._1 -> bits._2
              if (bits._2 != 0 && !faultingRequest) stores += bits._3
              delay = requestDelay
            }
          }

          // Track uncommitted physical destinations independently. Recovery
          // keeps only the architectural map (including this cycle's prefix).
          val e = dut.events
          val allocated = value(e.allocated)
          if (high(e.blockedPrf)) prfStalls += 1
          if (high(e.blockedRob)) robStalls += 1
          if (high(e.blockedPrf) || high(e.blockedRob))
            assert(allocated == 0, "allocated a second time while the packet was held")
          assert(outstanding + allocated <= dut.p.phys - 32)
          outstanding += allocated - value(e.freed)
          assert(outstanding >= 0)
          if (high(e.redirect)) outstanding = 0
          if (orderedConsumers > 0) {
            for (lane <- 0 until width if (value(e.issueMask) & (1 << lane)) != 0) {
              val issued = index(value(e.issuePc(lane)))
              if (issued > 0 && issued <= orderedConsumers) {
                assert(requests.nonEmpty, "load destination woke before response")
                grants(lane) += issued
              }
            }
          }
          var sawGap = false
          for (lane <- 0 until width) {
            val wb = io.retire(lane)
            if (high(wb.valid)) {
              assert(!sawGap, "retirement lanes must form a packed prefix")
              val i = index(value(wb.pc))
              committed += i
              if (value(wb.rd) != 0) writes += value(wb.rd).toInt -> value(wb.data)
            } else sawGap = true
          }
          dut.clock.step()
          cycle += 1
        }

        for (lane <- 0 until width if orderedConsumers > 0)
          assert(grants(lane).toVector == (1 to orderedConsumers).filter(_ % width == lane).toVector,
            "simultaneously awakened consumers must issue oldest first in each bank")
        if (requirePrfStall) assert(prfStalls >= 8)
        if (requireRobStall) assert(robStalls >= 8)
        io.halted.expect(true.B)
        io.trap.pc.expect((base + 4L * faultAt).U)
        io.trap.cause.expect(cause.U)
        io.trap.tval.expect(tval.U)
        assert(committed.toVector == (0 until faultAt).filterNot(wrongPath).toVector)
        assert(!committed.exists(wrongPath), "wrong-path instruction retired")
        for (_ <- 0 until 3) {
          io.mem.valid.expect(false.B)
          for (lane <- 0 until width) io.retire(lane).valid.expect(false.B)
          dut.clock.step()
        }
        Outcome(committed.toVector, writes.toVector, requests.toVector, stores.toVector, issueWhileWaiting)
      }

      // Three rows of consumers wake on one load response. The oldest
      // ready operation in each bank must win each grant.
      val consumers = 3 * width
      run(Seq(load) ++ Seq.fill(consumers)(0x00108113L) ++ Seq(stop),
        consumers + 1, 3, base + 4L * (consumers + 1), requestDelay = 14, orderedConsumers = consumers)

      // Reclaim and recycle more names than fit in any tested PRF. Branches
      // repeatedly kill younger writes to the same architectural register.
      val recycle = (1 to 32).flatMap { i =>
        Seq.fill(4)((i.toLong << 20) | 0x93L) ++ Seq(0x00000463L, 0x7ff00093L)
      }
      val recovered = run(recycle ++ Seq(0x00108113L, stop), recycle.size + 1, 3,
        base + 4L * (recycle.size + 1), wrongPath = (5 until recycle.size by 6).toSet)
      assert(recovered.writes.size == 129 && recovered.writes.last == (2 -> 33L))

      // A blocked head load does not prevent an independent younger operation
      // from issuing. The dependent operation still receives the loaded value,
      // and the later write to x1 checks WAW forwarding/ordering.
      val overlap = run(Seq(
        load,                 // x1 = 41, delayed port response
        0x00700113L,          // addi x2,x0,7 (independent)
        0x00108193L,          // addi x3,x1,1 (RAW)
        0x00900093L,          // addi x1,x0,9 (WAW after the load)
        0x00108213L,          // addi x4,x1,1
        stop
      ), 5, 3, base + 20, requestDelay = 8, watchWaitIssue = true)
      assert(overlap.issueWhileWaiting, "no younger independent issue observed during head wait")
      assert(overlap.writes == Vector(1 -> 41L, 2 -> 7L, 3 -> 42L, 1 -> 9L, 4 -> 10L))
      assert(overlap.requests.map(_._1) == Vector(0L))

      // Hold both inputs until the same physical producer wakes. A stale
      // scratchpad response of 41 must never replace the signed byte -4.
      val forwarded = run(Seq(0xffc00093L, 0x13L, 0x13L, 0x13L,
        0x0010a023L, 0x00008103L, 0x00110193L, stop), 7, 3, base + 28, requestDelay = 5)
      assert(forwarded.requests == Vector(0xfffffffcL -> 15L))
      assert(forwarded.writes.takeRight(2) == Vector(2 -> 0xfffffffcL, 3 -> 0xfffffffdL))

      // A partial store cannot supply a wider load, even at the same address.
      val partial = run(Seq(0x00000023L, load, stop), 2, 3, base + 8, requestDelay = 2)
      assert(partial.requests == Vector(0L -> 1L, 0L -> 0L))
      assert(partial.writes == Vector(1 -> 41L))

      // A load access fault arriving after backpressure must suppress younger
      // retirement. A store access fault must not produce a store side effect.
      val loadFault = run(Seq(load, 0x00700113L, 0x00302023L), 0, 5, 0,
        errorAt = 0, requestDelay = 5)
      assert(loadFault.committed.isEmpty && loadFault.writes.isEmpty)
      assert(loadFault.requests.map(_._1) == Vector(0L))
      val storeFault = run(Seq(0x00b00093L, store, 0x00700113L), 1, 7, 0,
        errorAt = 0, requestDelay = 4)
      assert(storeFault.committed == Vector(0) && storeFault.writes == Vector(1 -> 11L))
      assert(storeFault.stores.isEmpty && storeFault.requests.map(_._1) == Vector(0L))

      // Decode and fetch faults preserve the oldest committed prefix.
      run(Seq(0x00500093L, illegal, store), 1, 2, illegal)
      run(Seq(0x00500093L, 0x00100113L, store), 1, 1, base + 4, fetchErrorAt = 1)

      // Misaligned memory operations fault before creating an external request.
      run(Seq(0x00202083L, store), 0, 4, 2)
      run(Seq(0x00102123L, load), 0, 6, 2)

      // A taken branch kills both the wrong-path store and fault, then resumes
      // at its target. The sentinel store address must never reach the port.
      val redirect = run(Seq(
        0x00000663L,          // beq x0,x0,+12 -> instruction 3
        0x00102023L,          // wrong-path store to address zero
        illegal,              // wrong-path synchronous fault
        stop
      ), 3, 3, base + 12, wrongPath = Set(1, 2), forbiddenAddresses = Set(0L))
      assert(redirect.committed == Vector(0) && redirect.requests.isEmpty)

      if (width == 4) {
        // A predicted-sequential branch in lane two kills a fault in lane
        // three. The target must read the younger of the prefix's two WAWs.
        val prefix = run(Seq(0x00100093L, 0x00200093L, 0x00000463L, illegal,
          0x00108113L, stop), 5, 3, base + 20, wrongPath = Set(3))
        assert(prefix.writes == Vector(1 -> 1L, 1 -> 2L, 2 -> 3L))

        // The closest store is a byte write. An earlier same-row word
        // store must never satisfy this wider load through the bypass.
        val alias = run(Seq(0x00002023L, 0x00000023L, load, stop),
          3, 3, base + 12, requestDelay = 3, data = 0L)
        assert(alias.requests == Vector(0L -> 15L, 0L -> 1L, 0L -> 0L))
        assert(alias.writes == Vector(1 -> 0L))
      }

      if (config.deep) {
        // Block the head port long enough to exhaust names, then rows.
        // An operand in the last packet reads the last writer after refill.
        val changes = (1 to 63).map(i => (i.toLong << 20) | 0x113L)
        val dense = Seq(load) ++ changes ++ Seq(0x00110193L, stop)
        val full = run(dense, 65, 3, base + 260, requestDelay = 40, requirePrfStall = true)
        assert(full.writes == Vector(1 -> 41L) ++ (1L to 63L).map(i => 2 -> i) ++ Vector(3 -> 64L))
        val sparse = Seq(load) ++ Seq.fill(39)(0x13L) ++ Seq(0x00108113L, stop)
        val rows = run(sparse, 41, 3, base + 164, requestDelay = 40, requireRobStall = true)
        assert(rows.writes == Vector(1 -> 41L, 2 -> 42L))
      }

      // A misaligned taken jump reports its target and suppresses its suffix.
      run(Seq(0x00000163L, store), 0, 0, base + 2, forbiddenAddresses = Set(0L))
    }
  }
}
