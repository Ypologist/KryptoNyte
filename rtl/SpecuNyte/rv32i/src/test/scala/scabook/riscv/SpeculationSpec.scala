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
    // Only this simulation top exposes the RR veto. A reservation is a
    // grant only if it survives the following cycle's response check.
    class ObserveRetries extends RiscvSpeculative(config) {
      val observedLoadVeto = cancelRead.map { mask =>
        val port = IO(Output(UInt(config.width.W)))
        port := mask.asUInt
        port
      }
    }
    simulate(new ObserveRetries) { dut =>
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
        issueWhileWaiting: Boolean,
        redirects: Vector[Int],
        issuePairs: Vector[(Int, Int)]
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
        checkBufferedNames: Boolean = false,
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
        var responseCycle = -1
        var expectVeto = 0
        var outstanding = 0L
        var highWater = 0L
        var exchanged = false
        var prfStalls = 0
        var bothStalls = 0
        var robStalls = 0
        val grants = Array.fill(width)(ArrayBuffer.empty[Int])
        val redirects = ArrayBuffer.empty[Int]
        val issuePairs = ArrayBuffer.empty[(Int, Int)]
        val readyOrder = ArrayBuffer.empty[Int]

        dut.permitPrivate.foreach(_.poke(false.B))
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
              if (requests.isEmpty) responseCycle = cycle
              val faultingRequest = requests.size == errorAt
              requests += bits._1 -> bits._2
              if (bits._2 != 0 && !faultingRequest) stores += bits._3
              delay = requestDelay
            }
          }

          // A retirement redirect retains no pending names. An execute
          // redirect retains every live writer through the branch.
          val e = dut.events
          def occupiedNames = dut.p.phys - 32 - value(dut.control.get.freeNames.get)
          if (config.early) assert(occupiedNames == outstanding)
          val allocated = value(e.allocated)
          if (high(e.blockedPrf)) prfStalls += 1
          if (high(e.blockedRob)) robStalls += 1
          if (checkBufferedNames && high(e.blockedPrf) && high(e.blockedRob)) bothStalls += 1
          if (high(e.blockedPrf) || high(e.blockedRob))
            assert(allocated == 0, "allocated a second time while the packet was held")
          assert(outstanding + allocated <= dut.p.phys - 32)
          highWater = math.max(highWater, outstanding + allocated)
          exchanged ||= allocated > 0 && value(e.freed) > 0
          outstanding += allocated - value(e.freed)
          assert(outstanding >= 0)
          val redirect = high(e.redirect)
          val cutBack = e.repair.exists(x => high(x))
          val reusedFetch = e.earlyUsed.exists(x => high(x))
          assert(!reusedFetch || redirect)
          if (width == 2 && value(e.issueMask) == 3)
            issuePairs += index(value(e.issuePc(0))) -> index(value(e.issuePc(1)))
          if (orderedConsumers > 0) {
            // These runs deny all private reads. Every pre-response
            // reservation must be killed, lane for lane, at RR.
            assert(dut.observedLoadVeto.map(value).getOrElse(0L) == expectVeto,
              "missing or unmatched provisional load cancellation")
            expectVeto = 0
            for (lane <- 0 until width if (value(e.issueMask) & (1 << lane)) != 0) {
              val issued = index(value(e.issuePc(lane)))
              if (issued > 0 && issued <= orderedConsumers && config.leadInteger && requests.isEmpty) {
                expectVeto |= 1 << lane
              } else if (issued > 0 && issued <= orderedConsumers) {
                assert(requests.nonEmpty, "load destination woke before response")
                if (config.retimed && issued == 1)
                  assert(cycle == responseCycle + (if (config.drain) 2 else 1), "lost the first grant after load wakeup")
                grants(lane) += issued
                readyOrder += issued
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
          if (redirect) {
            val retained = if (cutBack) value(e.surviving.get)
                           else if (config.early) occupiedNames else 0L
            assert(retained >= 0 && retained <= outstanding)
            outstanding = retained
            // A reused packet was already on the port at cleanup.
            // Its successor must be on the port after that same edge.
            val after = index(value(io.fetchPc))
            if (reusedFetch) assert(after == fetchBase + width)
            redirects += (if (reusedFetch) fetchBase else after)
          }
          cycle += 1
        }

        assert(expectVeto == 0, "test ended before RR confirmed a cancellation")
        if (config.unified && orderedConsumers > 0)
          assert(readyOrder.toVector == (1 to orderedConsumers).toVector,
            "a younger instruction won priority over a ready older one")
        for (lane <- 0 until width if orderedConsumers > 0 && !config.unified)
          assert(grants(lane).toVector == (1 to orderedConsumers).filter(_ % width == lane).toVector,
            "simultaneously awakened consumers must issue oldest first in each bank")
        if (requirePrfStall) {
          assert(prfStalls >= 8)
          if (config.deep && !config.drain && config.extraRegisters == width) {
            // Four-at-a-time allocation above bit 63 must visit all 36
            // available names. Later replacements overlap old-name release.
            assert(highWater == config.phys - 32 && exchanged)
          }
        }
        if (requireRobStall) assert(robStalls >= 8)
        if (checkBufferedNames) {
          // A blocked head keeps all ROB slots and the two packets
          // between allocation and ROB insertion live at the same time.
          val resident = config.entries + 2 * width
          assert(highWater == resident, s"peak outstanding writers $highWater, expected $resident")
          assert(prfStalls == bothStalls, "a name shortage independently blocked rename")
          if (config.phys - 32 == resident) assert(bothStalls >= 8)
          else assert(prfStalls == 0)
        }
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
        Outcome(committed.toVector, writes.toVector, requests.toVector, stores.toVector,
          issueWhileWaiting, redirects.toVector, issuePairs.toVector)
      }

      // Three rows of consumers wake on one load response. The oldest
      // ready operation in each bank must win each grant.
      val consumers = 3 * width
      run(Seq(load) ++ Seq.fill(consumers)(0x00108113L) ++ Seq(stop),
        consumers + 1, 3, base + 4L * (consumers + 1), requestDelay = 14, orderedConsumers = consumers)

      if (config.retimed) {
        // The first four consumers read immediately after the deferred
        // load write. The next four consume those four WB ports in turn.
        val packed = run(Seq(load, 0x00108113L, 0x00208193L, 0x00308213L, 0x00408293L,
          0x00110313L, 0x00118393L, 0x00120413L, 0x00128493L, stop),
          9, 3, base + 36, requestDelay = 11, orderedConsumers = 4)
        assert(packed.writes == (1 to 9).map(i => i -> (if (i <= 5) 40L + i else 37L + i)))

        // A load retires before the miss (on the same edge in retimed).
        // The registered write must survive the squash. Neither the
        // wrong-path exception nor its store may reach the interface.
        val squash = run(Seq(load, 0x00000663L, illegal, store, 0x00108113L, stop),
          5, 3, base + 20, requestDelay = 9, wrongPath = Set(2, 3))
        assert(squash.redirects == Vector(4) && squash.requests == Vector(0L -> 0L))
        assert(squash.writes == Vector(1 -> 41L, 2 -> 42L))
      }

      if (config.drain) {
        // A late load fault follows a committed prefix. A younger branch
        // would take the wrong path if allowed to retire during cleanup.
        val partialFault = run(Seq(0x00700113L, load, 0x00000663L, store, illegal, stop),
          1, 5, 0, errorAt = 0, requestDelay = 9)
        // With checkpoints the target can execute while the load
        // waits. Its effects still lose to the delayed load fault.
        assert(partialFault.writes == Vector(2 -> 7L))
        assert(partialFault.redirects == (if (config.checkpoint) Vector(5) else Vector.empty))
        assert(partialFault.requests == Vector(0L -> 0L) && partialFault.stores.isEmpty)

        // Three head wraps. Each WAW supersedes a still-live name.
        // The first dependent pair must read the last writer twice.
        val chain = (1 to 96).map(i => (i.toLong << 20) | 0x93L)
        val wraps = run(chain ++ Seq(0x00108133L, 0x002101b3L, stop), 98, 3, base + 392)
        assert(wraps.writes == chain.indices.map(i => 1 -> (i + 1L)) ++ Seq(2 -> 192L, 3 -> 384L))
        assert(wraps.requests.isEmpty)

        // Acknowledging one store must not suppress or repeat another.
        val split = run(Seq(0x00700093L, store, 0x00102223L, store, stop),
          2, 7, 4, errorAt = 1, requestDelay = 6)
        assert(split.requests == Vector(0L -> 15L, 4L -> 15L) && split.stores == Vector(7L))
      }

      if (config.stream) {
        // Exercise every possible terminal position on the first reused
        // row. A miss in lane 3 can pop while its successor is sampled.
        for (lane <- 0 until width) {
          val n = config.entries + lane
          val prefix = (1 to n).map(i => (i.toLong << 20) | 0x93L)
          val recovery = run(prefix ++ Seq(0x00000463L, store, 0x00108113L, stop),
            n + 3, 3, base + 4L * (n + 3), wrongPath = Set(n + 1), forbiddenAddresses = Set(0L))
          assert(recovery.redirects == Vector(n + 2))
          assert(recovery.writes.last == (2 -> (n + 1L)))

          // A delayed fault from the final port user cannot authorize
          // even a previously completed younger store or register write.
          val failed = run(prefix ++ Seq(store, 0x00102223L, 0x00108113L, stop),
            n, 7, 0, errorAt = 0, requestDelay = 13, forbiddenAddresses = Set(4L))
          assert(failed.stores.isEmpty && failed.requests == Vector(0L -> 15L))
          assert(failed.writes == (1L to n.toLong).map(i => 1 -> i))
        }
      }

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

      // Hold both inputs until the same physical producer wakes.
      // The original RAM contract allows a same-row bypass. On the
      // private-load variants this address is outside private RAM.
      // The device read returns 41, independently of the previous store.
      val forwarded = run(Seq(0xffc00093L, 0x13L, 0x13L, 0x13L,
        0x0010a023L, 0x00008103L, 0x00110193L, stop), 7, 3, base + 28, requestDelay = 5)
      if (config.privateLoads) {
        assert(forwarded.requests == Vector(0xfffffffcL -> 15L, 0xfffffffcL -> 0L))
        assert(forwarded.writes.takeRight(2) == Vector(2 -> 41L, 3 -> 42L))
      } else {
        assert(forwarded.requests == Vector(0xfffffffcL -> 15L))
        assert(forwarded.writes.takeRight(2) == Vector(2 -> 0xfffffffcL, 3 -> 0xfffffffdL))
      }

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

      if (config.unified || config.early) {
        // x2 and x3 both depend on the delayed load. Their odd-lane
        // neighbors depend on them. Check service by both ports and
        // distinct writeback rows in the same physical bank.
        val packed = run(Seq(load, 0x00108093L, 0x00308113L, 0x00510213L,
          0x00708193L, 0x00918293L, stop), 6, 3, base + 24, requestDelay = 13)
        assert(packed.issuePairs.contains(2 -> 4) == config.unified)
        assert(packed.writes == Vector(1 -> 41L, 1 -> 42L, 2 -> 45L, 4 -> 50L, 3 -> 49L, 5 -> 58L))
      }

      if (config.early) {
        // Signed and unsigned comparisons must distinguish -1 from +1.
        // BLT takes the +8 target; BLTU falls through to the marker write.
        val signedBranch = run(Seq(
          0xfff00093L, // addi x1,x0,-1
          0x00100113L, // addi x2,x0,1
          0x0020c463L, // blt x1,x2,+8
          0x00300193L, // wrong-path marker
          stop
        ), 4, 3, base + 16, wrongPath = Set(3))
        assert(signedBranch.redirects == Vector(4))
        assert(signedBranch.writes == Vector(1 -> 0xffffffffL, 2 -> 1L))

        val unsignedBranch = run(Seq(
          0xfff00093L, // addi x1,x0,-1
          0x00100113L, // addi x2,x0,1
          0x0020e463L, // bltu x1,x2,+8
          0x00300193L, // marker proves the branch fell through
          stop
        ), 4, 3, base + 16)
        assert(unsignedBranch.redirects.isEmpty)
        assert(unsignedBranch.writes == Vector(1 -> 0xffffffffL, 2 -> 1L, 3 -> 3L))

        // A misaligned conditional target traps only when the branch is taken.
        val takenMisaligned = run(Seq(0x00000163L, stop), 0, 0, base + 2)
        assert(takenMisaligned.committed.isEmpty)
        val untakenMisaligned = run(Seq(0x00001163L, stop), 1, 3, base + 4)
        assert(untakenMisaligned.redirects.isEmpty)
        assert(untakenMisaligned.committed == Vector(0))

        // The lane-zero alignment exception wins over a younger lane-one
        // fetch fault in the same packet for both halfword and word accesses.
        val halfwordAlignment = run(Seq(0x00101083L, stop), 0, 4, 1,
          fetchErrorAt = 1)
        assert(halfwordAlignment.requests.isEmpty && halfwordAlignment.committed.isEmpty)
        val wordAlignment = run(Seq(0x00202083L, stop), 0, 4, 2,
          fetchErrorAt = 1)
        assert(wordAlignment.requests.isEmpty && wordAlignment.committed.isEmpty)

        // Exercise a nonzero row and a redirect after wrapping the ROB tail.
        val afterHeadAdvance = run(Seq(
          0x00000013L, 0x00000013L,
          0x00000663L, // beq x0,x0,+12 -> instruction 5
          0x00102023L, // wrong-path store
          0xffffffffL, // wrong-path fault
          stop
        ), 5, 3, base + 20, wrongPath = Set(3, 4), forbiddenAddresses = Set(0L))
        assert(afterHeadAdvance.redirects == Vector(5))
        assert(afterHeadAdvance.committed == Vector(0, 1, 2))
        assert(afterHeadAdvance.requests.isEmpty)

        val afterHeadWrap = run(Seq.fill(16)(0x00000013L) ++ Seq(
          0x00000663L, // beq x0,x0,+12 -> instruction 19
          0x00102023L, // wrong-path store
          0xffffffffL, // wrong-path fault
          stop
        ), 19, 3, base + 76, wrongPath = Set(17, 18), forbiddenAddresses = Set(0L))
        assert(afterHeadWrap.redirects == Vector(19))
        assert(afterHeadWrap.committed == (0 until 17).toVector)
        assert(afterHeadWrap.requests.isEmpty)

        // Preserve the lane-zero mapping when the second lane redirects,
        // including when both wait to retire behind a delayed load.
        val prefix = run(Seq(load, 0x00b00293L, 0x01100293L, 0x00000663L,
          0x77700293L, store, 0x00128313L, stop), 7, 3, base + 28,
          wrongPath = Set(4, 5), requestDelay = 12)
        assert(prefix.redirects == Vector(6))
        assert(prefix.writes == Vector(1 -> 41L, 5 -> 11L, 5 -> 17L, 6 -> 18L))
        assert(prefix.requests == Vector(0L -> 0L))

        // The oldest load errors on the same edge the branch two rows
        // behind it reaches execute. The trap suppresses the redirect.
        val tie = run(Seq(load, 0x13L, 0x13L, 0x13L, 0x00000463L, 0x00002023L,
          stop), 0, 5, 0, errorAt = 0)
        assert(tie.redirects.isEmpty && tie.stores.isEmpty)
        assert(tie.issuePairs.contains(4 -> 5))

        // A killed writer may not replace the link value of the redirecting
        // JALR. The indirect target consumes that surviving physical name.
        val link = run(Seq(0x00000097L, 0x13L, 0x014082e7L, 0x00700293L,
          store, 0x00128313L, stop), 6, 3, base + 24, wrongPath = Set(3, 4),
          forbiddenAddresses = Set(0L))
        assert(link.redirects == Vector(5))
        assert(link.writes.takeRight(2) == Vector(5 -> (base + 12), 6 -> (base + 13)))

        // A synchronous fault and a ready taken branch reach EX together.
        val olderError = run(Seq(illegal, 0x00000463L, store, stop), 0, 2, illegal,
          forbiddenAddresses = Set(0L))
        assert(olderError.redirects.isEmpty)

        // Both ready branches issue in this packet. Only the older
        // redirect may act, even when both predictions are wrong.
        val dualRedirect = run(Seq(
          0x00000663L,          // beq x0,x0,+12 -> instruction 3
          0x00000663L,          // beq x0,x0,+12 -> instruction 4
          illegal,
          stop
        ), 3, 3, base + 12, wrongPath = Set(1, 2))
        assert(dualRedirect.issuePairs.contains(0 -> 1))
        assert(dualRedirect.redirects == Vector(3))
        assert(dualRedirect.committed == Vector(0))

        // The younger ready branch redirects first while the older branch
        // waits on x1. Once the load wakes it, the older taken branch replaces
        // that path and kills its target store too.
        val overridePath = run(Seq(
          load,                 // x1 = 41
          0x00009a63L,          // bne x1,x0,+20 -> instruction 6
          0x00000663L,          // beq x0,x0,+12 -> instruction 5
          illegal,              // sequential wrong path
          0x00102223L,          // sequential wrong-path store
          0x00102223L,          // younger redirect target, later killed
          stop
        ), 6, 3, base + 24, wrongPath = Set(2, 3, 4, 5),
          requestDelay = 8, forbiddenAddresses = Set(4L))
        assert(overridePath.redirects == Vector(5, 6))
        assert(overridePath.requests.map(_._1) == Vector(0L))
        assert(overridePath.committed == Vector(0, 1))

        // A delayed fault at the oldest load masks an already executed younger
        // redirect. Its target store must not escape to the memory port.
        val faultMasksRedirect = run(Seq(
          load,
          0x00000663L,          // beq x0,x0,+12 -> instruction 4
          illegal,
          0x00102223L,
          0x00102223L
        ), 0, 5, 0, errorAt = 0, requestDelay = 8,
          wrongPath = Set(1, 2, 3, 4), forbiddenAddresses = Set(4L))
        assert(faultMasksRedirect.redirects == Vector(4))
        assert(faultMasksRedirect.committed.isEmpty && faultMasksRedirect.stores.isEmpty)
        assert(faultMasksRedirect.requests.map(_._1) == Vector(0L))

        // Each taken branch dispatches beside a younger WAW to x1. Recovery
        // discards that destination; later iterations must safely reuse names.
        val wawRecoveryProgram = (1 to 40).flatMap { i =>
          Seq(
            (i.toLong << 20) | 0x93L,               // addi x1,x0,i
            0x00000013L,                             // nop
            0x00000463L,                             // beq x0,x0,+8: skip next WAW
            ((1000L + i) << 20) | 0x93L             // wrong-path addi x1,x0,1000+i
          )
        } ++ Seq(0x00108113L, stop)                  // addi x2,x1,1
        val wawRecovery = run(wawRecoveryProgram, 161, 3, base + 644,
          wrongPath = (3 until 160 by 4).toSet)
        assert(wawRecovery.writes == (1 to 40).map(i => 1 -> i.toLong).toVector ++
          Vector(2 -> 41L))
        // Different branches can alias in the predictor after 64 words.
        assert(wawRecovery.redirects.take(16) == (0 until 16).map(i => 4 * i + 4).toVector)
      }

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
        val buffered = config.retimed && !config.drain && config.extraRegisters >= 2 * width
        // Eight extra names can fill both pre-ROB packets. Another
        // packet keeps the free-count guard high even on a full ROB.
        val full = run(dense, 65, 3, base + 260, requestDelay = 40,
          requirePrfStall = !config.turnover && !buffered,
          requireRobStall = config.turnover || buffered, checkBufferedNames = buffered)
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
