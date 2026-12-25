// Licensed under the Solderpad Hardware License v 2.1
package scabook.riscv

import chisel3._
import chisel3.simulator.EphemeralSimulator._
import org.scalatest.flatspec.AnyFlatSpec
import scala.collection.mutable

/** Directed checks for the single issue cycle implementation. */
class CycleSpec extends AnyFlatSpec {
  private val base = 0x80000000L
  private val nop = 0x00000013L
  private val ebreak = 0x00100073L

  it should "preserve ALU boundaries, serialization, and precise waits and redirects" in {
    simulate(new RiscvCycle) { dut =>
      val io = dut.io
      def flag(x: Bool): Boolean = x.peek().litToBoolean
      def value(x: UInt): Long = x.peek().litValue.toLong

      val program = Seq(
        0xfff00093L, // addi x1,x0,-1
        0x00100113L, // addi x2,x0,1
        0x002081b3L, // add x3,x1,x2: carry out of low half
        0x40110233L, // sub x4,x2,x1: borrow across low half
        0x0020b2b3L, // sltu x5,x1,x2
        0x0020a333L, // slt x6,x1,x2
        0x01f11413L, // slli x8,x2,31
        0x01f0d493L, // srli x9,x1,31
        0x41f0d513L, // srai x10,x1,31
        0x00845693L, // srli x13,x8,8: preserve zero above bit 31 through EX1
        0x41045713L, // srai x14,x8,16: preserve sign above bit 31
        0x01845793L, // srli x15,x8,24
        0x00700093L, // addi x1,x0,7 (WAW chain begins)
        0x00800093L, // addi x1,x0,8 (WAW, no source dependency)
        0x00108093L, // addi x1,x1,1
        0x00002583L, // lw x11,0(x0), delayed response
        0x00158613L, // addi x12,x11,1, must use completed load
        0x00c02023L, // sw x12,0(x0), delayed response
        0x00000663L, // beq x0,x0,+12
        0x00c02023L, // squashed store
        0xffffffffL, // squashed fetch error / illegal word
        ebreak)

      val writes = mutable.ArrayBuffer.empty[(Int, Long)]
      val stores = mutable.ArrayBuffer.empty[(Long, Long)]
      val waits = mutable.ArrayBuffer.empty[(Long, Long, Long)]
      var delayed = 0
      var wasReq = false
      var held = Option.empty[(Long, Long, Long)]
      var cycles = 0
      dut.reset.poke(true.B)
      io.byteWindow.poke(false.B)
      io.mem.ready.poke(true.B)
      io.mem.error.poke(false.B)
      io.mem.rdata.poke(41.U)
      io.fetch(0).inst.poke(nop.U)
      io.fetch(0).error.poke(false.B)
      dut.clock.step(2)
      dut.reset.poke(false.B)

      while (!flag(io.halted) && cycles < 160) {
        val pc = ((value(io.fetchPc) - base) / 4).toInt
        val word = program.lift(pc).getOrElse(0xffffffffL)
        io.fetch(0).inst.poke(word.U)
        io.fetch(0).error.poke((pc == 20 || pc >= program.length).B)

        val req = flag(io.mem.valid)
        if (req && !wasReq) delayed = if (value(io.mem.mask) == 0) 3 else 2
        val waiting = req && delayed > 0
        io.mem.ready.poke((!waiting).B)
        val bus = (value(io.mem.addr), value(io.mem.mask), value(io.mem.wdata))
        assert(held.isEmpty || (req && held.contains(bus)), "memory request changed while stalled")
        held = if (waiting) Some(bus) else None
        if (waiting) {
          waits += bus
          delayed -= 1
          io.retire(0).valid.expect(false.B)
        } else if (req) {
          if (bus._2 != 0) stores += bus._1 -> bus._3
          delayed = 0
        }
        wasReq = req

        if (flag(io.retire(0).valid)) {
          val retiredPc = value(io.retire(0).pc)
          val index = ((retiredPc - base) / 4).toInt
          assert(index >= 0 && index < program.length)
          assert(value(io.retire(0).inst) == program(index))
          if (value(io.retire(0).rd) != 0) writes += value(io.retire(0).rd).toInt -> value(io.retire(0).data)
        }
        dut.clock.step()
        cycles += 1
      }

      io.halted.expect(true.B)
      io.trap.cause.expect(3.U)
      io.trap.pc.expect((base + 21 * 4).U)
      assert(writes.toList == List(
        1 -> 0xffffffffL, 2 -> 1L, 3 -> 0L, 4 -> 2L, 5 -> 0L, 6 -> 1L,
        8 -> 0x80000000L, 9 -> 1L, 10 -> 0xffffffffL,
        13 -> 0x00800000L, 14 -> 0xffff8000L, 15 -> 0x80L, 1 -> 7L, 1 -> 8L, 1 -> 9L,
        11 -> 41L, 12 -> 42L))
      assert(stores.toList == List(0L -> 42L), "the younger store after the taken branch must be squashed")
      assert(waits.size == 5, "both load and store should experience backpressure")
      for (_ <- 0 until 3) {
        io.mem.valid.expect(false.B)
        io.retire(0).valid.expect(false.B)
        dut.clock.step()
      }
    }
  }
}
