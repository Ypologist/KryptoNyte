// Licensed under the Solderpad Hardware License v 2.1
package scabook.riscv

import chisel3._
import chisel3.simulator.EphemeralSimulator._
import org.scalatest.flatspec.AnyFlatSpec
import scala.collection.mutable.ArrayBuffer

class ReorderSpec extends AnyFlatSpec {
  private val base = 0x80000000L
  private val stop = 0x00100073L
  private val illegal = 0xffffffffL
  private val load = 0x00002083L // lw x1,0(x0)
  private val store = 0x00102023L // sw x1,0(x0)

  it should "execute around dependencies and expose only the precise committed prefix" in {
    simulate(new RiscvOutOfOrder) { dut =>
      val io = dut.io
      val ex = dut.execution
      val wb = io.retire(0)
      def high(x: Bool) = x.peek().litToBoolean
      def value(x: UInt) = x.peek().litValue.toLong
      def index(x: UInt) = ((value(x) - base) / 4).toInt
      val executed = ArrayBuffer.empty[Int]
      val skipped = ArrayBuffer.empty[Int]
      val writes = ArrayBuffer.empty[(Int, Long)]
      val stores = ArrayBuffer.empty[Long]
      val requests = ArrayBuffer.empty[Int]

      def run(program: Seq[Long], at: Int, cause: Int, tval: Long, errorAt: Int = -1,
              fetchError: Int = -1, wrongPath: Set[Int] = Set.empty): Unit = {
        executed.clear()
        skipped.clear()
        writes.clear()
        stores.clear()
        requests.clear()
        val committed = ArrayBuffer.empty[Int]
        io.byteWindow.poke(false.B)
        dut.reset.poke(true.B)
        dut.clock.step(2)
        dut.reset.poke(false.B)
        var memory = 41L
        var delay = 6
        var held = Option.empty[(Long, Long, Long)]
        var cycle = 0
        while (!high(io.halted) && cycle < 300) {
          val pc = index(io.fetchPc)
          io.fetch(0).inst.poke(program.lift(pc).getOrElse(illegal).U)
          io.fetch(0).error.poke((pc == fetchError).B)
          val req = high(io.mem.valid)
          val bad = req && index(wb.pc) == errorAt
          io.mem.ready.poke((!req || delay == 0).B)
          io.mem.error.poke(bad.B)
          io.mem.rdata.poke(memory.U)
          val bits = (value(io.mem.addr), value(io.mem.mask), value(io.mem.wdata))
          assert(held.isEmpty || (req && held.contains(bits)))
          held = None
          if (req) {
            if (delay > 0) {
              held = Some(bits)
              wb.valid.expect(false.B)
              delay -= 1
            } else {
              requests += index(wb.pc)
              assert(bits._1 == 0)
              if (!bad && bits._2 != 0) {
                wb.valid.expect(true.B)
                assert(bits._2 == 15)
                memory = bits._3
                stores += memory
              }
              delay = requests.size % 4
            }
          }
          if (high(ex.valid)) {
            executed += index(ex.pc)
            if (high(ex.skippedOlder)) skipped += index(ex.pc)
          }
          if (high(wb.valid)) {
            val i = index(wb.pc)
            committed += i
            assert(value(wb.inst) == program(i))
            if (value(wb.rd) != 0) writes += value(wb.rd).toInt -> value(wb.data)
          }
          dut.clock.step()
          cycle += 1
        }
        io.halted.expect(true.B)
        io.trap.pc.expect((base + 4 * at).U)
        io.trap.cause.expect(cause.U)
        io.trap.tval.expect(tval.U)
        assert(committed.toList == (0 until at).filterNot(wrongPath).toList)
        assert(!executed.exists(wrongPath))
        for (_ <- 0 until 4) {
          ex.occupancy.expect(0.U)
          ex.valid.expect(false.B)
          io.mem.valid.expect(false.B)
          wb.valid.expect(false.B)
          dut.clock.step()
        }
      }

      // x2 needs the older load. Younger x1 and its x3 consumer can both
      // execute while the load is blocked, without stealing x2's tag.
      run(Seq(load, 0x00108113L, 0x00700093L, 0x00208193L, 0x00310233L,
        store, load, 0x004082b3L, stop), 8, 3, base + 32)
      assert(executed.take(4).toList == List(0, 2, 3, 1))
      assert(skipped.take(2).toList == List(2, 3))
      assert(writes.toList == List(1 -> 41L, 2 -> 42L, 1 -> 7L, 3 -> 9L, 4 -> 51L, 1 -> 7L, 5 -> 58L))
      assert(requests.toList == List(0, 5, 6) && stores.toList == List(7L))

      // A long chain forces repeated tag wrap and simultaneous dispatch,
      // execution and commit, including read-modify-write of the same rd.
      run(Seq.fill(48)(0x00108093L) :+ stop, 48, 3, base + 192)
      assert(writes.map(_._2).toList == (1L to 48L).toList)

      // A younger store address can be ready when the older load faults.
      run(Seq(load, 0x00108113L, 0x00700193L, 0x00302023L), 0, 5, 0, errorAt = 0)
      assert(skipped.nonEmpty && stores.isEmpty && writes.isEmpty && requests.toList == List(0))
      run(Seq(0x00b00093L, store, load, 0x00200113L), 1, 7, 0, errorAt = 1)
      assert(writes.toList == List(1 -> 11L) && stores.isEmpty && requests.toList == List(1))
      run(Seq(0x00500093L, store, illegal, store), 2, 2, illegal)
      assert(stores.toList == List(5L))
      run(Seq(0x00202083L, store), 0, 4, 2)
      assert(requests.isEmpty)
      run(Seq(0x00102123L, load), 0, 6, 2)
      assert(requests.isEmpty)

      // Taken BEQ and JAL bypass a store and an instruction access fault.
      run(Seq(0x00000663L, store, illegal, 0x008000efL, store, 0x00108113L, stop),
        6, 3, base + 24, fetchError = 2, wrongPath = Set(1, 2, 4))
      assert(stores.isEmpty && writes.toList == List(1 -> (base + 16), 2 -> (base + 17)))
      run(Seq(0x00001163L, stop), 1, 3, base + 4)
      run(Seq(0x00000163L, store), 0, 0, base + 2)
      run(Seq(0x00000073L, store), 0, 11, 0)
      run(Seq(0x00100093L, store), 1, 1, base + 4, fetchError = 1)
      assert(stores.isEmpty && requests.isEmpty)
    }
  }
}
