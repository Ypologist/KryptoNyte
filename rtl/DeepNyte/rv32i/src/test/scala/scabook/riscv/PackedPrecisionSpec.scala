// Licensed under the Solderpad Hardware License v 2.1
package scabook.riscv

import chisel3._
import chisel3.simulator.EphemeralSimulator._
import org.scalatest.flatspec.AnyFlatSpec
import scala.collection.mutable.ArrayBuffer

/** Acceptance checks for the packed, four-wide DeepNyte retirement path. */
class Ribbon64PrecisionSpec extends PackedPrecisionSpec(PackedConfig())

class Weft64PrecisionSpec extends PackedPrecisionSpec(PackedConfig(pace = true))

class Dash64PrecisionSpec extends PackedPrecisionSpec(PackedConfig(pace = true, loadGap = 2))

class Step64PrecisionSpec extends PackedPrecisionSpec(PackedConfig(pace = true, loadGap = 2, continueStore = true))

class Pool64PrecisionSpec extends PackedPrecisionSpec(PackedConfig(pace = true, loadGap = 2, continueStore = true, pooled = true))

class Line64PrecisionSpec extends PackedPrecisionSpec(PackedConfig(pace = true, loadGap = 3, continueStore = true, registerCut = true, stageWrites = true))

class Pool128PrecisionSpec extends PackedPrecisionSpec(PackedConfig(entries = 128, pace = true, loadGap = 2, continueStore = true, pooled = true))

class Silk64PrecisionSpec extends PackedPrecisionSpec(PackedConfig(pace = true, loadGap = 2, continueStore = true, registerCut = true, stageWrites = true, localSelect = true))

class Flight64PrecisionSpec extends PackedPrecisionSpec(PackedConfig(pace = true, loadGap = 2, continueStore = true, registerCut = true, pooled = true, aheadRead = true))

class Harp64PrecisionSpec extends PackedPrecisionSpec(PackedConfig(pace = true, loadGap = 2, continueStore = true, registerCut = true, pooled = true, aheadRead = true, pattern = true))

class Turn64PrecisionSpec extends PackedPrecisionSpec(PackedConfig(pace = true, loadGap = 2, continueStore = true, registerCut = true, pooled = true, aheadRead = true, pattern = true, refillDispatch = true))

class Span64PrecisionSpec extends PackedPrecisionSpec(PackedConfig(pace = true, loadGap = 2, continueStore = true, registerCut = true, pooled = true, aheadRead = true, pattern = true, refillDispatch = true, linkLogic = true))

class Knot64PrecisionSpec extends PackedPrecisionSpec(PackedConfig(pace = true, loadGap = 2, continueStore = true, registerCut = true, pooled = true, aheadRead = true, pattern = true, refillDispatch = true, linkLogic = true, secondBlock = true, cascade = true))

class Braid64PrecisionSpec extends PackedPrecisionSpec(PackedConfig(pace = true, loadGap = 2, continueStore = true, registerCut = true, pooled = true, aheadRead = true, pattern = true, refillDispatch = true, linkLogic = true, secondBlock = true))

class Quay64PrecisionSpec extends PackedPrecisionSpec(PackedConfig(pace = true, loadGap = 2, continueStore = true, registerCut = true, pooled = true, aheadRead = true, pattern = true, refillDispatch = true, linkLogic = true, registeredRead = true, stageWrites = true, prefixRank = true))

class Cove64PrecisionSpec extends PackedPrecisionSpec(PackedConfig(pace = true, loadGap = 2, continueStore = true, registerCut = true, pooled = true, aheadRead = true, pattern = true, refillDispatch = true, linkLogic = true, registeredRead = true, stageWrites = true, striped = true, parallelRank = true))

class Bay64PrecisionSpec extends PackedPrecisionSpec(PackedConfig(pace = true, loadGap = 2, continueStore = true, registerCut = true, pooled = true, aheadRead = true, pattern = true, refillDispatch = true, linkLogic = true, registeredRead = true, stageWrites = true, striped = true))

class Arc64PrecisionSpec extends PackedPrecisionSpec(PackedConfig(pace = true, loadGap = 2, continueStore = true, registerCut = true, pooled = true, aheadRead = true, pattern = true, refillDispatch = true, linkLogic = true, registeredRead = true, stageWrites = true))

abstract class PackedPrecisionSpec(config: PackedConfig) extends AnyFlatSpec {
  it should "retire compactly and preserve precise order across redirects, faults and wrap" in {
    simulate(new PackedDeep(config)) { dut =>
      val io = dut.io
      val base = 0x80000000L
      val stop = 0x00100073L
      def u32(x: Long): Long = x & 0xffffffffL
      def n(x: UInt): Long = x.peek().litValue.toLong & 0xffffffffL
      def high(x: Bool): Boolean = x.peek().litToBoolean
      def pcIndex(pc: Long): Int = ((pc - base) / 4).toInt
      def addi(rd: Int, rs: Int, imm: Int): Long =
        u32(((imm.toLong & 0xfffL) << 20) | (rs.toLong << 15) | (rd.toLong << 7) | 0x13L)
      def sw(rs2: Int, off: Int, rs1: Int = 0, funct3: Int = 2): Long = {
        val x = off.toLong & 0xfffL
        u32(((x >> 5) << 25) | (rs2.toLong << 20) | (rs1.toLong << 15) |
          (funct3.toLong << 12) | ((x & 31L) << 7) | 0x23L)
      }
      def beq(rs1: Int, rs2: Int, off: Int): Long = {
        val x = off.toLong & 0x1fffL
        u32((((x >> 12) & 1L) << 31) | (((x >> 5) & 0x3fL) << 25) |
          (rs2.toLong << 20) | (rs1.toLong << 15) | (((x >> 1) & 0xfL) << 8) |
          (((x >> 11) & 1L) << 7) | 0x63L)
      }
      val mul = 0x02108333L // mul x6,x1,x1

      final case class Run(retired: Vector[(Int, Int, Long)], stores: Vector[(Long, Long, Long)],
                           issued: Vector[Int], cycles: Int, repairs: Int, probes: Int, orderedReads: Int,
                           linked: Vector[(Int, Int)], grants: Vector[Set[Int]])
      def run(program: Vector[Long], faultStore: Int = -1, stallStore: Int = -1,
              byteWindow: Boolean = false, maxCycles: Int = 900,
              probe: Boolean = false, deny: Boolean = false, readFault: Boolean = false,
              secondFault: Int = -1): Run = {
        dut.reset.poke(true.B)
        dut.permitPrivate.get.poke(probe.B)
        dut.load2.get.ready.poke(probe.B)
        dut.load2.get.error.poke(deny.B)
        dut.load2.get.data.poke(99.U)
        io.byteWindow.poke(byteWindow.B)
        io.mem.ready.poke(false.B)
        io.mem.error.poke(false.B)
        io.mem.rdata.poke(0.U)
        dut.clock.step(2)
        dut.reset.poke(false.B)
        val retired = ArrayBuffer.empty[(Int, Int, Long)]
        val stores = ArrayBuffer.empty[(Long, Long, Long)]
        val issued = ArrayBuffer.empty[Int]
        val linked = ArrayBuffer.empty[(Int, Int)]
        val grants = ArrayBuffer.empty[Set[Int]]
        var storeCount = 0
        var stallCount = 0
        var cycles = 0
        var repairs = 0
        var probes = 0
        var orderedReads = 0
        while (!high(io.halted) && cycles < maxCycles) {
          val first = pcIndex(n(io.fetchPc))
          for (lane <- 0 until 4) {
            io.fetch(lane).inst.poke(program.lift(first + lane).getOrElse(stop).U)
            io.fetch(lane).error.poke(false.B)
          }
          dut.fetch2.foreach { port =>
            val next = pcIndex(n(dut.fetch2Pc.get))
            for (lane <- 0 until 4) {
              port(lane).inst.poke(program.lift(next + lane).getOrElse(stop).U)
              port(lane).error.poke((secondFault >= 0 && next + lane == secondFault).B)
            }
          }
          val req = high(io.mem.valid)
          val mask = n(io.mem.mask)
          if (high(dut.load2.get.valid)) probes += 1
          if (req && mask == 0) orderedReads += 1
          val fault = req && (if (mask != 0) storeCount == faultStore else readFault)
          val stall = req && mask != 0 && storeCount == stallStore && stallCount < 9
          io.mem.ready.poke((req && !stall).B)
          io.mem.error.poke(fault.B)
          io.mem.rdata.poke(41.U)
          if (req && mask != 0 && !stall) {
            stores += ((n(io.mem.addr), mask, n(io.mem.wdata)))
            storeCount += 1
          }
          if (stall) stallCount += 1
          if (high(dut.events.redirect)) repairs += 1
          val issueMask = n(dut.events.issueMask).toInt
          if ((issueMask & 9) == 9)
            linked += ((pcIndex(n(dut.events.issuePc(0))), pcIndex(n(dut.events.issuePc(3)))))
          grants += (0 until 4).filter(lane => (issueMask & (1 << lane)) != 0)
            .map(lane => pcIndex(n(dut.events.issuePc(lane)))).toSet
          for (lane <- 0 until 4 if (issueMask & (1 << lane)) != 0)
            issued += pcIndex(n(dut.events.issuePc(lane)))
          for (lane <- 0 until 4 if high(io.retire(lane).valid)) {
            val r = io.retire(lane)
            retired += ((pcIndex(n(r.pc)), n(r.rd).toInt, if (n(r.rd) == 0) 0L else n(r.data)))
          }
          dut.clock.step()
          cycles += 1
        }
        assert(cycles < maxCycles, s"did not halt within $maxCycles cycles")
        Run(retired.toVector, stores.toVector, issued.toVector, cycles, repairs, probes, orderedReads, linked.toVector, grants.toVector)
      }

      // A blocked first store remains stable, then the second store faults.
      // The younger arithmetic result must not retire after the trap.
      val storeProgram = Vector(addi(1, 0, 11), addi(2, 0, 22), sw(1, 16),
        sw(2, 20), addi(3, 0, 33), stop)
      val failedStore = run(storeProgram, faultStore = 1, stallStore = 0)
      assert(failedStore.stores == Vector((16L, 15L, 11L), (20L, 15L, 22L)))
      assert(failedStore.retired == Vector((0, 1, 11L), (1, 2, 22L), (2, 0, 0L)))
      io.trap.pc.expect((base + 12).U)
      io.trap.cause.expect(7.U)
      io.trap.tval.expect(20.U)

      // The branch skips a younger store and multiply. Older independent
      // producers and a WAW chain retire in order; the target store observes the increment of x5=42.
      val redirectProgram = Vector(
        addi(1, 0, 3), addi(2, 0, 5), mul,
        addi(5, 0, 40), addi(5, 5, 2), beq(6, 6, 20),
        sw(5, 24), mul, addi(6, 0, 99), sw(5, 28),
        addi(6, 5, 1), sw(6, 32), stop)
      val redirected = run(redirectProgram)
      assert(redirected.issued.contains(7) || redirected.issued.contains(8),
        s"expected wrong-path work to be presented: ${redirected.issued}")
      assert(redirected.retired == Vector(
        (0, 1, 3L), (1, 2, 5L), (2, 6, 9L), (3, 5, 40L),
        (4, 5, 42L), (5, 0, 0L), (10, 6, 43L), (11, 0, 0L)))
      assert(redirected.stores == Vector((32L, 15L, 43L)),
        s"wrong-path store escaped or target value was stale: ${redirected.stores}")

      // The default singleton uses the spare read port. Its denied data
      // (99) must not wake a consumer. The binding retry returns 41, or
      // takes the precise load fault before the following store.
      val base4 = 0x80000237L // lui x4,0x80000
      val load5 = 0x00022283L // lw x5,0(x4)
      if (config.cascade) {
        def coGranted(r: Run, pcs: Int*): Boolean = r.grants.exists(g => pcs.forall(g.contains))
        def add(rd: Int, rs1: Int, rs2: Int): Long =
          u32((rs2.toLong << 20) | (rs1.toLong << 15) | (rd.toLong << 7) | 0x33L)
        def lw(rd: Int, off: Int, rs1: Int = 4): Long = {
          val x = off.toLong & 0xfffL
          u32((x << 20) | (rs1.toLong << 15) | (2L << 12) | (rd.toLong << 7) | 0x03L)
        }

        // Two results from one grant feed both inputs of a later ALU instruction.
        // The intervening instruction is unrelated; the consumer must use both
        // bypassed results. The following instruction adds 5, producing 47.
        val bothOperands = run(Vector(
          addi(1, 0, 40), addi(2, 0, 2), addi(8, 0, 99),
          add(3, 1, 2), // PC 3 is nonadjacent to both producers.
          addi(4, 3, 5), sw(4, 84), stop))
        assert(coGranted(bothOperands, 0, 1, 3), s"ALU producers did not share a grant: ${bothOperands.grants}")
        assert(bothOperands.retired.find(_._1 == 4).exists(_._3 == 47L))
        assert(bothOperands.stores == Vector((84L, 15L, 47L)))

        // A single producer feeds one operand of a nonadjacent consumer while other
        // instructions occupy the intervening positions.
        val oneOperand = run(Vector(
          addi(1, 0, 40), addi(8, 0, 99), addi(9, 0, 98),
          addi(2, 1, 7), addi(3, 2, 1), sw(3, 88), stop))
        assert(coGranted(oneOperand, 0, 3), s"producer/consumer did not share a grant: ${oneOperand.grants}")
        assert(oneOperand.stores == Vector((88L, 15L, 48L)))

        // A dependent branch is eligible beside its producer when a slot is free.
        // The taken target store proves that the branch saw the forwarded value;
        // the fall-through store must be annulled.
        val branchBypass = run(Vector(
          addi(1, 0, 7), addi(8, 0, 99), beq(1, 1, 12),
          sw(8, 92), addi(2, 0, 1), sw(1, 96), stop))
        assert(coGranted(branchBypass, 0, 2), s"branch did not share producer grant: ${branchBypass.grants}")
        assert(branchBypass.stores == Vector((96L, 15L, 7L)))

        // A dependent load address shares a grant with its base producer. The returned
        // memory value (41) must then reach the store data path.
        val loadBypass = run(Vector(
          base4, lw(5, 0), addi(6, 5, 1), sw(6, 100), stop))
        assert(coGranted(loadBypass, 0, 1), s"load did not share producer grant: ${loadBypass.grants}")
        assert(loadBypass.stores == Vector((100L, 15L, 42L)))

        // A denied private read is provisional only. Its consumer chain must replay
        // using the ordered read value (41), with no stale 99-derived store data.
        val replayLoad = run(Vector(
          base4, load5, addi(6, 5, 1), addi(7, 6, 2), sw(7, 104), stop),
          probe = true, deny = true)
        assert(replayLoad.probes > 0 && replayLoad.orderedReads == 1)
        assert(replayLoad.retired.filter(r => r._1 >= 2).map(_._3) == Vector(42L, 44L, 0L))
        assert(replayLoad.stores == Vector((104L, 15L, 44L)))
      }
      if (config.linkLogic) {
        def imm(rd: Int, rs: Int, fn: Int, x: Int): Long =
          addi(rd,rs,x) | (fn.toLong << 12)
        // A chain of strictly dependent shifts, including WAW, takes
        // two real lanes. Each source and intermediate result is observed.
        // The default words beyond the stop are independent traps.
        // They can occupy lane three even though they never retire.
        // Keep that occupied-lane control, then let the unreachable
        // suffix depend on the last result so the spare lane exists.
        def afterStop(rd: Int) = Vector.fill(config.entries)(addi(rd,rd,0))
        val operations = Vector(addi(1,0,-7), imm(2,1,4,6), imm(2,2,5,1),
          imm(3,2,1,4), imm(4,3,5,0x404), sw(4,88), stop)
        val busy = run(operations)
        if (config.cascade) {
          assert(busy.grants.exists(g => g.contains(0) && g.contains(1)))
        } else if (!config.striped) {
          assert(busy.linked.contains((1,7)) && !busy.linked.contains((1,2)))
        } else {
          // Slots 1 and 5 contend, freeing a lane for 2. Fill all four
          // banks explicitly with a dependent pair waiting for a multiply.
          assert(busy.linked.contains((1,2)))
          val full = run(Vector(addi(1,0,3), mul, imm(2,6,4,6), imm(3,2,5,1),
            addi(8,6,1), addi(9,6,2), addi(10,6,3), addi(11,6,4), sw(3,88), stop))
          assert(full.linked.contains((2,7)) && !full.linked.contains((2,3)))
          assert(full.stores == Vector((88L,15L,7L)))
        }
        val logic = run(operations ++ afterStop(4))
        assert(logic.retired == busy.retired && logic.stores == busy.stores)
        if (config.cascade) assert(logic.grants.exists(g => g.contains(2) && g.contains(3)))
        else assert(logic.linked.contains((1,2)) && logic.linked.contains((3,4)))
        assert(logic.retired.map(_._3) ==
          Vector(0xfffffff9L,0xffffffffL,0x7fffffffL,0xfffffff0L,0xffffffffL,0L))
        assert(logic.stores == Vector((88L,15L,0xffffffffL)))
        val lap = run(Vector.fill(63)(addi(1,1,1)) ++ Vector(
          imm(5,1,4,-1),imm(5,5,1,1),sw(5,100),stop) ++ afterStop(5))
        if (config.cascade) assert(lap.grants.exists(g => g.contains(62) && g.contains(63)) ||
          lap.grants.exists(g => g.contains(63) && g.contains(64)))
        else assert(lap.linked.contains((63,64)))
        assert(lap.stores == Vector((100L,15L,0xffffff80L)))
        // Producer on ordinary lane one cannot lend lane zero's value.
        val other = run(Vector(addi(1,0,77),imm(2,0,6,15),imm(3,2,4,7),sw(3,104),stop))
        if (config.cascade) assert(other.grants.exists(g => g.contains(1) && g.contains(2)))
        else assert(!other.linked.contains((0,2)))
        assert(other.stores == Vector((104L,15L,8L)))
        // Reject a provisional input to the first operation. Both
        // destinations must be replayed from the final ordered value.
        val trial = Vector(base4, load5, imm(6,5,4,3), imm(7,6,1,2), sw(7,92), stop) ++ afterStop(7)
        val retry = run(trial, probe = true, deny = true)
        assert(retry.linked.count(_ == (2,3)) == 2)
        assert(retry.retired.map(_._1) == (0 to 4).toVector)
        assert(retry.retired.slice(1,4).map(_._3) == Vector(41L,42L,168L))
        assert(retry.stores == Vector((92L,15L,168L)))
        val deniedPair = run(trial, probe = true, deny = true, readFault = true)
        assert(deniedPair.linked.contains((2,3)) && deniedPair.stores.isEmpty)
        assert(deniedPair.retired.map(_._1) == Vector(0))
        io.trap.pc.expect((base+4).U)
        io.trap.cause.expect(Cause.loadAccess)
        if (config.registeredRead) {
          // Denying the read must not steer on the private bus value 99.
          // The older store succeeds in both runs. The correct load of
          // 41 changes the path, or the binding error ends the prefix.
          val branchBinding = Vector(base4, addi(1,0,55), sw(1,12), addi(7,0,41),
            load5, beq(5,7,12), sw(1,16), addi(8,0,1), sw(1,20), stop)
          val ok = run(branchBinding, probe = true, deny = true)
          assert(ok.probes == 1 && ok.orderedReads == 1 && ok.repairs >= 1)
          assert(ok.retired.map(_._1) == Vector(0,1,2,3,4,5,8))
          assert(ok.retired(4)._3 == 41L)
          assert(ok.stores == Vector((12L,15L,55L), (20L,15L,55L)))
          val fault = run(branchBinding, probe = true, deny = true, readFault = true)
          assert(fault.probes == 1 && fault.orderedReads == 1)
          assert(fault.retired.map(_._1) == Vector(0,1,2,3))
          assert(fault.stores == Vector((12L,15L,55L)))
          io.trap.pc.expect((base + 16).U)
          io.trap.cause.expect(Cause.loadAccess)
          io.trap.tval.expect(base.U)
        }
        // A shift with a reserved upper immediate is not eligible.
        val bad = run(Vector(imm(8,0,6,13),imm(9,8,1,32),sw(9,96),stop))
        assert(!bad.linked.contains((0,1)) && bad.stores.isEmpty)
        assert(bad.retired == Vector((0,8,13L)))
        io.trap.pc.expect((base+4).U)
        io.trap.cause.expect(2.U)
      }
      val probeProgram = Vector(base4, load5, addi(6, 5, 1), sw(6, 56), stop)
      val denied = run(probeProgram, probe = true, deny = true)
      assert(denied.probes == 1 && denied.orderedReads == 1)
      assert(denied.stores == Vector((56L, 15L, 42L)))
      val failed = run(probeProgram, probe = true, deny = true, readFault = true)
      assert(failed.probes == 1 && failed.orderedReads == 1 && failed.stores.isEmpty)
      assert(failed.retired.map(_._1) == Vector(0))
      io.trap.pc.expect((base + 4).U)
      io.trap.cause.expect(5.U)
      io.trap.tval.expect(base.U)
      // The multiply delays resolution until after the wrong path has
      // obtained a successful read. Its result must never escape the cut.
      val annul = run(Vector(base4, addi(1,0,7), mul, beq(6,6,16),
        load5, sw(1,60), addi(7,5,1), addi(6,5,1), sw(6,64), stop), probe = true)
      assert(annul.probes == 1 && annul.orderedReads == 0 && annul.repairs == 1)
      assert(annul.issued.contains(5) && annul.retired.map(_._1) == Vector(0,1,2,3,7,8))
      assert(annul.stores == Vector((64L,15L,1L)))
      io.trap.cause.expect(3.U)

      // Exercise compact issue/retirement over more than 128 instruction
      // positions without tying assertions to a physical row or lane pattern.
      val body = Vector.fill(140)(addi(7, 7, 1))
      val wrapped = run(body :+ stop, maxCycles = 1800)
      assert(wrapped.retired.size == 140, s"retired ${wrapped.retired.size} instructions")
      assert(wrapped.retired.map(_._1) == (0 until 140).toVector)
      assert(wrapped.retired.take(140).forall(r => r._2 == 7 && r._3 == r._1 + 1L))
      io.trap.pc.expect((base + 560).U)
      io.trap.cause.expect(3.U)

      // Each JAL skips a wrong-path store. The dispatch and retirement
      // streams are contiguous even when the PC crosses a predicted target.
      // More than two laps of both rings mix writers, nonwriters and stores.
      val packed = Vector.fill(70)(Vector(addi(7, 7, 1), 0x0080006fL, sw(7, 40),
        addi(0, 0, 0), sw(7, 44))).flatten
      val laps = run(packed :+ stop, stallStore = 0, maxCycles = 2000)
      assert(laps.retired.map(_._1) == (0 until packed.length).filter(_ % 5 != 2))
      assert(laps.stores == (1 to 70).map(i => (44L, 15L, i.toLong)))
      io.trap.pc.expect((base + packed.size*4).U)
      io.trap.cause.expect(3.U)
      // Redirect while the queue is populated. The target's two
      // dependent writers may use free names from the annulled suffix.
      // Leave the first store and everything after it in the FIFO.
      // Vary alignment across a complete wrap of both ring and queue.
      for (prefix <- Seq(0, 59, 60, 61, 62, 63, 124, 127)) {
        val padding = Vector.fill(prefix)(addi(11, 11, 1))
        val repaired = run(padding ++ Vector(addi(1, 0, 7), mul, beq(6, 6, 16),
          addi(1, 0, 99), sw(1, 72), sw(6, 76),
          addi(1, 1, 1), addi(1, 1, 1), sw(1, 80), addi(1, 1, 1), sw(1, 84), stop),
          stallStore = 0)
        assert(repaired.repairs == 1)
        assert(repaired.retired.drop(prefix).map(_._1 - prefix) == Vector(0,1,2,6,7,8,9,10))
        assert(repaired.stores == Vector((80L,15L,9L), (84L,15L,10L)))
      }

      val misaligned = run(Vector(addi(1, 0, 17), sw(1, 48), sw(1, 3), sw(1, 52), stop))
      assert(misaligned.stores == Vector((48L, 15L, 17L)))
      assert(misaligned.retired.map(_._1) == Vector(0,1))
      io.trap.pc.expect((base + 8).U)
      io.trap.cause.expect(6.U)
      io.trap.tval.expect(3.U)

      // One hot branch changes from always taken to always not taken.
      // Keeping a saturated counter stuck high still gets the ISA right.
      // Require adaptation in addition to the exact loop and result count.
      val train = run(Vector(addi(1, 0, 9), addi(4, 0, 96),
        addi(1, 1, -1), beq(1, 0, 8) | 0x5000L, addi(2, 2, 1),
        addi(3, 3, 1), beq(3, 4, -16) | 0x4000L, stop), maxCycles = 2200)
      assert(train.retired.count(_._1 == 3) == 96)
      assert(train.retired.filter(_._1 == 4).map(_._3) == (1L to 87L))
      assert(train.repairs > 0 && train.repairs < 32, s"training redirects ${train.repairs}")

      if (config.secondBlock) {
        // A cold sequential guess points to word four. JAL actually selects
        // word five. A fault on the rejected word must never reach commit.
        val stale = run(Vector(0x0140006fL, stop, stop, stop, sw(1,108),
          addi(4,0,44), sw(4,112), stop), secondFault = 4)
        assert(stale.repairs == 0 && stale.retired.map(_._1) == Vector(0,5,6))
        assert(stale.stores == Vector((112L,15L,44L)))
        io.trap.cause.expect(3.U)
        // The identical fault on an accepted continuation must be precise.
        val prefix = Vector.fill(4)(addi(1,1,1))
        val fault = run(prefix ++ Vector(sw(1,108), stop), secondFault = 4)
        assert(fault.retired.map(_._1) == Vector(0,1,2,3) && fault.stores.isEmpty)
        io.trap.pc.expect((base+16).U)
        io.trap.cause.expect(1.U)
      }

      // Byte-window store at address +1 checks unaligned lane selection; an
      // illegal instruction then traps exactly and suppresses younger work.
      val illegal = 0xffffffffL
      val byteProgram = Vector(addi(1, 0, 0x5a), sw(1, 1, funct3 = 0),
        illegal, addi(2, 0, 77), stop)
      val byteTrap = run(byteProgram, byteWindow = true)
      assert(byteTrap.stores == Vector((1L, 1L, 0x5aL)))
      assert(byteTrap.retired == Vector((0, 1, 0x5aL), (1, 0, 0L)))
      io.trap.pc.expect((base + 8).U)
      io.trap.cause.expect(2.U)
      io.trap.tval.expect(illegal.U)
    }
  }
}
