// Licensed under the Solderpad Hardware License v 2.1
package scabook.riscv

import chisel3._
import chisel3.simulator.EphemeralSimulator._
import org.scalatest.flatspec.AnyFlatSpec
import scala.collection.mutable

class SuperscalarSpec extends AnyFlatSpec {
  private val base = 0x80000000L
  private val ebreak = 0x00100073L
  private val illegal = 0xffffffffL
  private val sw = 0x00102023L // sw x1,0(x0)
  private val lw = 0x00002103L // lw x2,0(x0)
  private val nop = 0x13L

  val configs = (1 to 4).map(w => (w, false)) :+ (1, true)
  for ((width, staged) <- configs) it should s"retire the oldest legal prefix at width $width (staged=$staged)" in {
    simulate(new InOrder(width, staged)) { dut =>
      exercise(width, staged, dut.io, dut.reset, dut.clock)
    }
  }
  it should "preserve precise exceptions and bypasses in the partitioned scalar" in {
    simulate(new RiscvCycle) { dut =>
      exercise(1, true, dut.io, dut.reset, dut.clock)
    }
  }

  it should "hold EX1 products through memory waits and preserve fault precedence" in {
    simulate(new RiscvCycle(zmmul = true)) { dut =>
      exercise(1, true, dut.io, dut.reset, dut.clock, zmmul = true)
    }
  }

  it should "retire only older products on a wide exception" in {
    simulate(new InOrder(4, zmmul = true)) { dut =>
      exercise(4, false, dut.io, dut.reset, dut.clock, zmmul = true)
    }
  }

  private def exercise(width: Int, staged: Boolean, io: CoreIO, reset: Reset, clock: Clock,
                       zmmul: Boolean = false): Unit = {
      io.byteWindow.poke(false.B)
      def high(x: Bool): Boolean = x.peek().litToBoolean
      def value(x: UInt): Long = x.peek().litValue.toLong
      val writes = mutable.ArrayBuffer.empty[(Int, Long)]
      val stores = mutable.ArrayBuffer.empty[Long]
      val groups = mutable.ArrayBuffer.empty[List[Int]]
      val reasons = mutable.Set.empty[Long]

      def run(code: Seq[Long], faultIndex: Int, cause: Int, tval: Long,
              memError: Boolean = false, fetchError: Int = -1, skipped: Set[Int] = Set.empty): Unit = {
        writes.clear()
        stores.clear()
        groups.clear()
        reasons.clear()
        reset.poke(true.B)
        clock.step(2)
        reset.poke(false.B)
        var delay = 3
        var held = Option.empty[(Long, Long, Long)]
        var cycles = 0
        while (!high(io.halted) && cycles < 100) {
          val pc = ((value(io.fetchPc) - base) / 4).toInt
          for (i <- 0 until width) {
            io.fetch(i).inst.poke(code.lift(pc + i).getOrElse(illegal).U)
            io.fetch(i).error.poke((pc + i == fetchError).B)
          }
          val req = high(io.mem.valid)
          val waitForMem = req && delay > 0
          io.mem.ready.poke((!waitForMem).B)
          io.mem.error.poke((req && memError).B)
          io.mem.rdata.poke(41.U)
          val bits = (value(io.mem.addr), value(io.mem.mask), value(io.mem.wdata))
          assert(held.isEmpty || (req && held.contains(bits)))
          held = Option.when(waitForMem)(bits)
          if (waitForMem) {
            delay -= 1
            io.issued.expect(0.U)
            io.retire.foreach(_.valid.expect(false.B))
          } else if (req && !memError && bits._2 != 0) {
            assert(bits._1 == (if (high(io.byteWindow)) 3 else 0) && bits._2 == 15)
            stores += bits._3
          }
          reasons += value(io.block)
          val pcs = io.retire.filter(r => high(r.valid)).map { r =>
            val i = ((value(r.pc) - base) / 4).toInt
            assert(value(r.inst) == code(i))
            if (value(r.rd) != 0) writes += value(r.rd).toInt -> value(r.data)
            i
          }.toList
          if (pcs.nonEmpty) groups += pcs
          clock.step()
          cycles += 1
        }
        io.halted.expect(true.B)
        io.trap.cause.expect(cause.U)
        io.trap.pc.expect((base + faultIndex * 4).U)
        io.trap.tval.expect(tval.U)
        assert(groups.flatten.toSeq == (0 until faultIndex).filterNot(skipped))
        for (_ <- 0 until 3) {
          io.mem.valid.expect(false.B)
          io.retire.foreach(_.valid.expect(false.B))
          clock.step()
        }
      }

      if (staged) {
        // The newest producer supplies both operands. A faulting store
        // must still report its effective address, even under a wait.
        run(Seq(0x00500093L, 0x00108093L, 0x00108133L, 0x00212423L, sw),
          3, 7, 20, memError = true)
        assert(writes.toList == List(1 -> 5L, 1 -> 6L, 2 -> 12L) && stores.isEmpty)
        // A bypassed indirect target clears bit zero and skips a
        // store with an injected fetch fault. An unaligned target instead traps precisely.
        run(Seq(0x00000097L, 0x01108093L, 0x00008167L, sw, ebreak),
          4, 3, base + 16, fetchError = 3, skipped = Set(3))
        assert(writes.last == (2 -> (base + 12)) && stores.isEmpty)
        run(Seq(0x00300093L, 0x00008167L, sw), 1, 0, 2)
        assert(writes.toList == List(1 -> 3L) && stores.isEmpty)
      }

      val product = 0x02108133L // mul x2,x1,x1
      val setup = 0x00700093L
      if (zmmul) {
        for (fn <- 4 to 7) {
          val unsupported = product | (fn.toLong << 12)
          run(Seq(setup, sw, product, unsupported, product, sw), 3, 2, unsupported)
          assert(writes.toList == List(1 -> 7L, 2 -> 49L) && stores.toList == List(7L))
        }
        run(Seq(setup, product, sw), 1, 1, base + 4, fetchError = 1)
        assert(writes.toList == List(1 -> 7L) && stores.isEmpty)
        run(Seq(setup, sw, product, sw), 1, 7, 0, memError = true)
        assert(writes.toList == List(1 -> 7L) && stores.isEmpty)
      } else {
        run(Seq(product, sw), 0, 2, product)
        assert(writes.isEmpty && stores.isEmpty)
      }

      // Fill the entire window and test every partial slide length.
      val independent = (1 to 12).map(i => (i.toLong << 20) | (i << 7) | 0x13)
      run(independent :+ ebreak, 12, 3, base + 48)
      assert(groups.forall(_.size == width))
      for (k <- 1 until width) {
        val dependent = 0x00108793L // addi x15,x1,1
        run((independent.take(k) :+ dependent) ++ independent.drop(k) :+ ebreak, 13, 3, base + 52)
        assert(groups.head.size == k && writes(k) == (15 -> 2L))
      }
      // The last lane faults while every older operation retires exactly once.
      run(independent.take(width - 1) ++ Seq(illegal, sw), width - 1, 2, illegal)
      assert(writes.size == width - 1 && stores.isEmpty)

      // A pair of independent writers, then a consumer of both. Allow WAR
      // but split WAW and same-group RAW. A load use waits through MEM/WB.
      run(Seq(0x00500093L, 0x00600113L, 0x002081b3L, 0x00900093L,
        0x00400213L, 0x00a00213L, 0x001202b3L, sw, lw, 0x00110313L, ebreak),
        10, 3, base + 40)
      if (width == 2) assert(groups.take(2).toList == List(List(0, 1), List(2, 3)))
      assert(writes.toList == List(1 -> 5L, 2 -> 6L, 3 -> 11L, 1 -> 9L, 4 -> 4L,
        4 -> 10L, 5 -> 19L, 2 -> 41L, 6 -> 42L))
      assert(stores.toList == List(9L))
      if (width == 2) assert(Set(2L, 3L, 6L, 8L).subsetOf(reasons.toSet))
      run(Seq(sw, sw, lw, ebreak), 3, 3, base + 12)
      assert((width == 1 || reasons.contains(4L)) && stores.size == 2)
      run(Seq(0x06300013L, 0x00100093L, ebreak), 2, 3, base + 8)
      assert(groups.head == List(0, 1).take(width) && writes.toList == List(1 -> 1L))

      // Taken BEQ in slot one squashes a younger store and a fetch error.
      run(Seq(nop, 0x00000663L, sw, illegal, ebreak), 4, 3, base + 16,
        fetchError = 3, skipped = Set(2, 3))
      assert(stores.isEmpty && groups.head == List(0, 1).take(width))
      // JAL from slot one, bypass its link into a nontrivial target.
      run(Seq(nop, 0x00c000efL, sw, illegal, 0x00408113L, sw, ebreak),
        6, 3, base + 24, fetchError = 2, skipped = Set(2, 3))
      assert(writes.toList == List(1 -> (base + 8), 2 -> (base + 12)))
      assert(stores.toList == List(base + 8))
      run(Seq(0x00001163L, nop, ebreak), 2, 3, base + 8) // untaken BNE to PC+2
      run(Seq(0x00000163L, sw), 0, 0, base + 2)
      assert(stores.isEmpty)
      run(Seq(0x00500093L, illegal, sw), 1, 2, illegal)
      assert(writes.toList == List(1 -> 5L) && stores.isEmpty)
      // An unsupported M word, invalid SLLI, reserved JALR funct3, FENCE.I and CSRRW.
      val unsupportedM = if (zmmul) 0x020040b3L else 0x020000b3L
      for (bad <- Seq(unsupportedM, 0x02001093L, 0x000010e7L, 0x0000100fL, 0x300010f3L)) {
        run(Seq(bad, sw), 0, 2, bad)
        assert(writes.isEmpty && stores.isEmpty)
      }
      run(Seq(sw, illegal), 1, 2, illegal)
      assert(stores.size == 1)
      run(Seq(nop, sw), 1, 1, base + 4, fetchError = 1)
      assert(stores.isEmpty)
      run(Seq(0x00000073L, sw), 0, 11, 0)
      assert(stores.isEmpty)
      run(Seq(0x00202103L, sw), 0, 4, 2)
      assert(stores.isEmpty)
      run(Seq(0x00102123L, nop), 0, 6, 2)
      assert(stores.isEmpty)
      run(Seq(lw, 0x00700193L, 0x0000006fL), 0, 5, 0, memError = true)
      assert(writes.isEmpty)
      run(Seq(0x00700193L, sw, sw), 1, 7, 0, memError = true)
      assert(writes.toList == List(3 -> 7L) && stores.isEmpty)

      // The textbook environment accepts a word spanning two aligned words.
      io.byteWindow.poke(true.B)
      run(Seq(0x02900093L, 0x001021a3L, 0x00302103L, ebreak), 3, 3, base + 12)
      assert(stores.toList == List(41L) && writes.toList == List(1 -> 41L, 2 -> 41L))
  }
}
