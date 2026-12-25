// Licensed under the Solderpad Hardware License v 2.1
package scabook.riscv

import chisel3._
import chisel3.simulator.EphemeralSimulator._
import org.scalatest.flatspec.AnyFlatSpec
import scala.collection.mutable.ArrayBuffer

/** Directed architectural and timing checks for the four-wide D7mul window. */
class D7mulPrecisionSpec extends ProductPrecisionChecks(DeepWindow.d7mul)
class Mul4PrecisionSpec extends ProductPrecisionChecks(DeepWindow.mul4)
class TagZmmulPrecisionSpec extends ProductPrecisionChecks(DeepWindow.tag.copy(zmmul = true))

abstract class ProductPrecisionChecks(config: Window) extends AnyFlatSpec {
  private val local = config.localProducts
  private val units = if (local || config.zmmul) 4 else 1
  private val base = 0x80000000L
  private val stop = 0x00100073L // ebreak: precise terminal trap
  private val illegal = 0xffffffffL

  private def r(f7: Int, rs2: Int, rs1: Int, f3: Int, rd: Int): Long =
    ((f7.toLong << 25) | (rs2.toLong << 20) | (rs1.toLong << 15) |
      (f3.toLong << 12) | (rd.toLong << 7) | 0x33L) & 0xffffffffL
  private def addi(rd: Int, rs1: Int, imm: Int): Long =
    (((imm.toLong & 0xfffL) << 20) | (rs1.toLong << 15) | (rd.toLong << 7) | 0x13L) & 0xffffffffL
  private def lui(rd: Int, imm20: Int): Long =
    ((imm20.toLong << 12) | (rd.toLong << 7) | 0x37L) & 0xffffffffL
  private def lw(rd: Int, rs1: Int = 0, imm: Int = 0): Long =
    (((imm.toLong & 0xfffL) << 20) | (rs1.toLong << 15) | (2L << 12) | (rd.toLong << 7) | 0x03L) & 0xffffffffL
  private def sw(rs2: Int, rs1: Int = 0, imm: Int = 0): Long = {
    val u = imm.toLong & 0xfffL
    (((u >> 5) << 25) | (rs2.toLong << 20) | (rs1.toLong << 15) | (2L << 12) |
      ((u & 31L) << 7) | 0x23L) & 0xffffffffL
  }
  private def beq(rs1: Int, rs2: Int, offset: Int): Long = {
    val u = offset.toLong & 0x1fffL
    ((((u >> 12) & 1L) << 31) | (((u >> 5) & 0x3fL) << 25) |
      (rs2.toLong << 20) | (rs1.toLong << 15) | (((u >> 1) & 0xfL) << 8) |
      (((u >> 11) & 1L) << 7) | 0x63L) & 0xffffffffL
  }

  it should s"support $units products per cycle and preserve precise D7 retirement" in {
    simulate(new RiscvSpeculative(config)) { dut =>
      final case class Run(
        writes: Vector[(Int, Long)], retired: Vector[Int], requests: Vector[(Long, Long, Long)],
        issueCycles: Vector[(Int, Int)], requestCycles: Vector[Int], redirects: Vector[Int],
        redirectCycles: Vector[Int], trapPc: Long, trapCause: Long, linked: Int, committed: Int
      )

      def run(program: Seq[Long], delay: Int = 0, loadData: Long = 0L,
                  errorRequest: Int = -1): Run = {
        val io = dut.io
        assert(io.retire.length == 4, "D7mul must retain four fetch/retire lanes")
        def high(x: Bool): Boolean = x.peek().litToBoolean
        def value(x: UInt): Long = x.peek().litValue.toLong & 0xffffffffL
        def index(pc: Long): Int = ((pc - base) / 4).toInt
        val writes = ArrayBuffer.empty[(Int, Long)]
        val retired = ArrayBuffer.empty[Int]
        val requests = ArrayBuffer.empty[(Long, Long, Long)]
        val requestCycles = ArrayBuffer.empty[Int]
        val issueCycles = ArrayBuffer.empty[(Int, Int)]
        val redirects = ArrayBuffer.empty[Int]
        val redirectCycles = ArrayBuffer.empty[Int]
        var linked = 0
        var committed = 0
        var requestWait = delay
        var pending = Option.empty[(Long, Long, Long)]
        var cycle = 0
        io.byteWindow.poke(false.B)
        io.mem.ready.poke(false.B)
        io.mem.error.poke(false.B)
        io.mem.rdata.poke(0.U)
        dut.reset.poke(true.B)
        dut.clock.step(2)
        dut.reset.poke(false.B)

        while (!high(io.halted) && cycle < 1200) {
          val fetch = index(value(io.fetchPc))
          for (lane <- 0 until 4) {
            val i = fetch + lane
            io.fetch(lane).inst.poke(program.lift(i).getOrElse(illegal).U)
            io.fetch(lane).error.poke(false.B)
          }

          val req = high(io.mem.valid)
          val accepted = req && requestWait == 0
          io.mem.ready.poke((!req || requestWait == 0).B)
          io.mem.error.poke((accepted && requests.size == errorRequest).B)
          io.mem.rdata.poke(loadData.U)
          val reqBits = (value(io.mem.addr), value(io.mem.mask), value(io.mem.wdata))
          assert(pending.isEmpty || (req && pending.contains(reqBits)), "memory request changed while stalled")
          pending = None
          if (req) {
            if (requestWait > 0) {
              pending = Some(reqBits)
              requestWait -= 1
            } else {
              requests += reqBits
              requestCycles += cycle
              requestWait = delay
            }
          }

          val ev = dut.events
          ev.pairGrant.foreach(v => linked += value(v).toInt)
          ev.pairRetire.foreach(v => committed += value(v).toInt)
          val mask = value(ev.issueMask).toInt
          var mulGrants = 0
          for (lane <- 0 until 4 if (mask & (1 << lane)) != 0) {
            val pcIndex = index(value(ev.issuePc(lane)))
            issueCycles += cycle -> pcIndex
            if (program.lift(pcIndex).exists(inst => ((inst >> 25) & 0x7fL) == 1L && (inst & 0x407fL) == 0x33L))
              mulGrants += 1
          }
          assert(mulGrants <= units, s"more than $units integer multiply grant in cycle $cycle")
          val redirect = high(ev.redirect)
          val reused = ev.earlyUsed.exists(high)

          var gap = false
          for (lane <- 0 until 4) {
            val wb = io.retire(lane)
            if (high(wb.valid)) {
              assert(!gap, "retirement must be a packed prefix")
              retired += index(value(wb.pc))
              if (value(wb.rd) != 0) writes += value(wb.rd).toInt -> value(wb.data)
            } else gap = true
          }
          dut.clock.step()
          if (redirect) {
            val after = index(value(io.fetchPc))
            if (reused) assert(after == fetch + 4)
            redirects += (if (reused) fetch else after)
            redirectCycles += cycle
          }
          cycle += 1
        }
        io.halted.expect(true.B)
        Run(writes.toVector, retired.toVector, requests.toVector, issueCycles.toVector, requestCycles.toVector,
          redirects.toVector, redirectCycles.toVector, value(io.trap.pc), value(io.trap.cause), linked, committed)
      }

      if (config.compound.nonEmpty) {
        def mul(d: Int, a: Int, b: Int) = r(1, b, a, 0, d)
        def add(d: Int, a: Int, b: Int) = r(0, b, a, 0, d)
        val setup = Seq(addi(1, 0, -2), addi(2, 0, 7), addi(3, 0, 17), addi(4, 0, 0))
        // Four independent writes are still visible. Both operand orders
        // work and the same-name ADD replaces only the second committed map.
        val pair = Seq(mul(5, 1, 2), add(5, 5, 3), mul(6, 1, 2), add(7, 3, 6))
        // The speculation past a short EBREAK keeps both follower banks
        // occupied with ready traffic. It must never be displaced.
        val short = setup ++ pair ++ Seq(add(8, 5, 7), sw(8))
        val busy = run(short :+ stop, delay = 7)
        assert(busy.committed == 0 && busy.requests == Vector((0L, 15L, 6L)))
        // Keep the next packets dependent on x8 so both banks really
        // are idle on the producer edge. Observe both original results.
        val padded = short ++ Seq.fill(32)(addi(0, 8, 0))
        val got = run(padded :+ stop, delay = 7)
        assert(got.writes.drop(4) == Vector(5 -> 0xfffffff2L, 5 -> 3L, 6 -> 0xfffffff2L,
          7 -> 3L, 8 -> 6L))
        assert(got.requests == Vector((0L, 15L, 6L)) && got.retired == padded.indices.toVector)
        assert(got.committed == 2, s"expected two compounds, saw $got")
        val grant = got.issueCycles.map { case (c, i) => i -> c }.toMap
        assert(grant(4) == grant(5) && grant(6) == grant(7))

        // A packet boundary, a double use, a high product or a discarded
        // destination leaves the operations separate.
        val separate = run(setup.take(3) ++ Seq(mul(5, 1, 2), add(6, 5, 3),
          mul(7, 1, 2), add(8, 7, 7), addi(0, 0, 0),
          r(1, 2, 1, 1, 9), add(10, 9, 3), mul(0, 1, 2), add(11, 0, 2), stop))
        assert(separate.committed == 0 && separate.writes.takeRight(3) ==
          Vector(9 -> 0xffffffffL, 10 -> 16L, 11 -> 7L))

        // An unavailable third source cannot hold up MUL. The original
        // ADD waits for the load. An older fault kills even a completed pair.
        val wait = run(setup ++ Seq(lw(9), mul(5, 1, 2), add(7, 9, 5), stop),
          delay = 22, loadData = 20)
        assert(wait.committed == 0 && wait.writes.last == (7 -> 6L))
        val g = wait.issueCycles.map { case (c, i) => i -> c }.toMap
        assert(g(5) < wait.requestCycles.head && g(6) > wait.requestCycles.head)
        val fault = run(Seq(lw(9), mul(5, 0, 0), add(7, 0, 5), sw(7), stop),
          delay = 20, errorRequest = 0)
        assert(fault.linked > 0 && fault.committed == 0 && fault.retired.isEmpty)
        assert(fault.trapPc == base && fault.trapCause == 5L && fault.requests.size == 1)
        val squash = run(Seq(beq(0, 0, 16), mul(5, 0, 0), add(7, 0, 5), sw(7),
          addi(5, 0, 11), addi(7, 5, 1), stop))
        assert(squash.linked > 0 && squash.committed == 0 && squash.requests.isEmpty)
        assert(squash.writes == Vector(5 -> 11L, 7 -> 12L))
      }

      // compute all four RV32M multiply variants with precise signedness
      locally {
        val p = Seq(addi(1, 0, -2), lui(2, 0x80000),
          r(1, 2, 1, 0, 3),   // mul
          r(1, 2, 1, 1, 4),   // mulh: signed x signed
          r(1, 2, 1, 2, 5),   // mulhsu: signed x unsigned
          r(1, 2, 1, 3, 6),   // mulhu: unsigned x unsigned
          stop)
        val got = run(p)
        assert(got.writes == Vector(1 -> 0xfffffffeL, 2 -> 0x80000000L,
          3 -> 0L, 4 -> 1L, 5 -> 0xffffffffL, 6 -> 0x7fffffffL))
        assert(got.retired == (0 until 6).toVector)
      }

      // preserve RAW and WAW values while serializing multiply grants
      locally {
        val p = Seq(addi(1, 0, 6), addi(2, 0, 7), r(1, 2, 1, 0, 3),
          r(1, 2, 3, 0, 1), // dependent WAW to x1, result 294
          r(1, 1, 1, 0, 4), stop)
        val got = run(p)
        assert(got.writes == Vector(1 -> 6L, 2 -> 7L, 3 -> 42L, 1 -> 294L, 4 -> 86436L))
        val mulCycles = got.issueCycles.collect { case (c, i) if Set(2, 3, 4)(i) => c }
        assert(mulCycles.size == 3 && mulCycles.sliding(2).forall(x => x(1) > x(0)))
      }

      // redirect from a multiply-dependent branch and suppress wrong-path effects
      locally {
        val p = Seq(addi(1, 0, 9), addi(2, 0, 9), r(1, 2, 1, 0, 3),
          beq(3, 3, 12), r(1, 2, 1, 0, 4), sw(3), addi(5, 0, 5), stop)
        val got = run(p)
        assert(got.retired == Vector(0, 1, 2, 3, 6))
        assert(got.writes == Vector(1 -> 9L, 2 -> 9L, 3 -> 81L, 5 -> 5L))
        assert(got.requests.isEmpty)
        assert(got.redirects.contains(6))
      }

      // commit an older multiply before an unsupported DIV traps and block younger work
      locally {
        val div = r(1, 2, 1, 4, 4) // DIV encoding is unsupported by Zmmul
        val p = Seq(addi(1, 0, 12), addi(2, 0, 3), r(1, 2, 1, 0, 3), div,
          addi(5, 0, 77), stop)
        val got = run(p)
        assert(got.retired == Vector(0, 1, 2))
        assert(got.writes == Vector(1 -> 12L, 2 -> 3L, 3 -> 36L))
        assert(got.trapPc == base + 12 && got.trapCause == 2L)
      }

      // hold dependent load, multiply, and store ordering across memory wait
      locally {
        val p = Seq(addi(3, 0, 5), lw(1), r(1, 3, 1, 0, 2), sw(2), stop)
        val got = run(p, delay = 9, loadData = 9)
        assert(got.writes == Vector(3 -> 5L, 1 -> 9L, 2 -> 45L))
        assert(got.requests == Vector((0L, 0L, 0L), (0L, 15L, 45L)))
        val dependentMulCycle = got.issueCycles.collectFirst { case (c, 2) => c }.get
        assert(dependentMulCycle > got.requestCycles.head, "load dependent multiply issued before load response")
        val fail = run(p, delay = 4, errorRequest = 0)
        assert(fail.trapPc == base + 4 && fail.trapCause == 5L)
        assert(fail.writes == Vector(3 -> 5L) && fail.requests.length == 1)
        assert(got.retired == (0 until 4).toVector)
      }

      if (local) {
        // Producer and consumer occupy different banks. Read on the WB
        // edge, before the next-cycle PRF contents are available.
        val p = Seq(addi(1, 0, 6), addi(2, 0, 7), r(1, 2, 1, 0, 3),
          addi(4, 3, 1), r(1, 3, 3, 0, 5), addi(6, 5, 1), sw(6), stop)
        val got = run(p, delay = 5)
        val grants = got.issueCycles.map { case (c, i) => i -> c }.toMap
        assert(grants(3) == grants(2) + config.laneStages + 1)
        assert(grants(4) == grants(3))
        assert(grants(5) == grants(4) + config.laneStages + 1)
        assert(got.writes.takeRight(4) == Vector(3 -> 42L, 4 -> 43L, 5 -> 1764L, 6 -> 1765L))
        assert(got.requests == Vector((0L, 15L, 1765L)))

        // For the same bank an ordinary operation two issue edges after
        // a four-stage product would need the same completion port.
        val block = Vector.tabulate(48) { g =>
          Vector.tabulate(4) { i =>
            val d = 1 + ((4*g + i) % 24)
            if (g % 4 < 2) r(1, 0, 0, 0, d) else addi(d, 0, 17 + i)
          }
        }.flatten
        val mixed = run(block :+ stop)
        assert(mixed.retired == block.indices.toVector)
        assert(mixed.writes == block.indices.toVector.map { i =>
          (1 + i % 24) -> (if ((i / 4) % 4 < 2) 0L else 17L + i % 4)
        })
        val returns = mixed.issueCycles.filter(_._2 < block.size).map { case (cycle, index) =>
          (index % 4, cycle + (if (index / 4 % 4 < 2) config.laneStages else 2))
        }
        assert(returns.size == block.size && returns.distinct.size == returns.size)
      }

      // A younger product must really occupy EX at the redirect edge.
      // Reuse x6 immediately on the corrected path and consume that value.
      locally {
        // Local units drain an independent suffix before the late branch.
        // Make that suffix wake with the branch to force real overlap.
        val source = if (units == 4) 3 else 1
        val p = Seq(addi(1, 0, 6), addi(2, 0, 7), r(1, 2, 1, 0, 3), beq(3, 3, 29 * 4)) ++
          Vector.fill(27)(r(1, 2, source, 0, 6)) ++
          Seq(sw(6), addi(6, 0, 5), r(1, 1, 6, 0, 7), stop)
        val got = run(p)
        assert(got.redirects == Vector(32))
        val kill = got.redirectCycles.head
        assert(got.issueCycles.exists { case (c, i) =>
          i >= 4 && i < 31 && kill - c >= 2 && kill - c <= (if (local) config.laneStages + 1 else 3)
        })
        assert(got.retired == Vector(0, 1, 2, 3, 32, 33))
        assert(got.writes.takeRight(2) == Vector(6 -> 5L, 7 -> 30L))
        assert(got.requests.isEmpty)
      }

      // Rotate the function *within each bank* on consecutive grants.
      // Distinct high/low results make a one-cycle tag slip observable.
      if (units == 4) {
        val count = 128
        def fn(i: Int): Int = ((i / 4) + i) % 4
        val expected = Vector(381L, 0L, 0xffffff81L, 0xffffff7eL)
        val p = Seq(addi(1, 0, -127), addi(2, 0, -3), addi(3, 0, 0), addi(4, 0, 0)) ++
          Vector.tabulate(count)(i => r(1, 2, 1, fn(i), 5 + (i % 16))) ++ Seq(stop)
        val got = run(p)
        assert(got.retired == (0 until 4 + count).toVector)
        assert(got.writes.drop(4) == Vector.tabulate(count)(i => (5 + (i % 16)) -> expected(fn(i))))
        for (lane <- 0 until 4) {
          val grants = got.issueCycles.collect {
            case (c, i) if i >= 4 && i < 4 + count && i % 4 == lane => (c, fn(i - 4))
          }
          assert(grants.zip(grants.drop(1)).exists { case ((t, f), (u, g)) => u == t + 1 && f != g })
        }
      }

      // Wrap the ROB and reuse destination names while the unit stays full.
      locally {
        val count = 256
        val p = Seq(addi(1, 0, 6), addi(2, 0, 7), addi(3, 0, 0), addi(4, 0, 0)) ++
          Vector.tabulate(count)(i => r(1, 2, 1, 0, 5 + (i % 16))) ++
          Seq(addi(21, 20, 1), r(1, 2, 1, 0, 0), stop)
        val got = run(p)
        assert(got.retired == (0 until p.length - 1).toVector)
        assert(got.writes.drop(4) == (Vector.tabulate(count)(i => (5 + (i % 16)) -> 42L) :+ (21 -> 43L)))
        val cycles = got.issueCycles.collect { case (c, i) if i >= 4 && i < 4 + count => c }
        val indices = got.issueCycles.collect { case (_, i) if i >= 4 && i < 4 + count => i }
        // The initial four wait on the same two producers. The shared
        // control rotates through the banks. The local units grant together.
        assert(indices.take(4) == Vector(4, 5, 6, 7))
        assert(indices.sorted == (4 until 4 + count).toVector)
        assert(cycles.size == count)
        if (units == 4) {
          val full = cycles.groupBy(identity).collect { case (t, grants) if grants.size == 4 => t }
          assert(full.size >= 32)
        } else assert(cycles.last - cycles.head == count - 1)
      }
    }
  }
}
