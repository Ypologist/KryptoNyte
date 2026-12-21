// Licensed under the Solderpad Hardware License v 2.1
// See: https://solderpad.org/licenses/SHL-2.1/
package scabook.riscv

import chisel3._
import chisel3.simulator.EphemeralSimulator._
import org.scalatest.flatspec.AnyFlatSpec
import scala.collection.mutable

class TextbookCoreSmokeSpec extends AnyFlatSpec {
  private val Base = 0x80000000L

  // addi x1,x0,7+thread; addi x2,x1,5; sw x2,64(x0); jal x0,0.
  private def instruction(pc: Long, thread: Int = 0): Long = (pc - Base) match {
    case 0  => ((7L + thread) << 20) | 0x93L
    case 4  => 0x00508113L
    case 8  => 0x04202023L
    case _  => 0x0000006fL
  }

  for (forwarding <- Seq(false, true)) {
    it should s"execute a dependent pair and store with forwarding=$forwarding" in {
      simulate(new RiscvPipelined(initPC = Base, enableZmmul = false, enableForwarding = forwarding)) { dut =>
        dut.io.imem.inst.poke(0x13.U)
        dut.io.dmem.readData.poke(0.U)
        dut.reset.poke(true.B)
        dut.clock.step(5)
        dut.reset.poke(false.B)
        val stores = mutable.ArrayBuffer.empty[(Long, Long)]
        for (_ <- 0 until 40) {
          dut.io.imem.inst.poke(instruction(dut.io.imem.addr.peek().litValue.toLong).U)
          if (dut.io.dmem.memWrite.peek().litToBoolean)
            stores += ((dut.io.dmem.addr.peek().litValue.toLong, dut.io.dmem.writeData.peek().litValue.toLong))
          dut.clock.step(1)
        }
        assert(stores.toList == List((64L, 12L)))
      }
    }
  }

  it should "keep all four register contexts independent" in {
    simulate(new RiscvBarrel4T(initPC = Base, enableZmmul = false)) { dut =>
      dut.io.bypassCaches.poke(true.B)
      dut.io.imemRefill.ready.poke(false.B)
      dut.io.dmemRefill.ready.poke(false.B)
      dut.io.imemResp.valid.poke(false.B)
      dut.io.imemResp.bits.ready.poke(false.B)
      dut.io.imemResp.bits.readData.poke(0.U)
      dut.io.dmemResp.valid.poke(false.B)
      dut.io.dmemResp.bits.ready.poke(false.B)
      dut.io.dmemResp.bits.readData.poke(0.U)
      dut.io.threadReset.poke(0.U)
      for (i <- 0 until 4) dut.io.threadResetPC(i).poke(Base.U)
      dut.io.rawImem.inst.poke(0x13.U)
      dut.io.rawDmem.readData.poke(0.U)
      dut.reset.poke(true.B)
      dut.clock.step(5)
      dut.reset.poke(false.B)
      val stores = mutable.ArrayBuffer.empty[(Int, Long, Long)]
      for (_ <- 0 until 80) {
        val thread = dut.io.currentThread.peek().litValue.toInt
        val pc = dut.io.rawImem.addr.peek().litValue.toLong
        dut.io.rawImem.inst.poke(instruction(pc, thread).U)
        if (dut.io.rawDmem.memWrite.peek().litToBoolean)
          stores += ((dut.io.retiredThread.peek().litValue.toInt,
            dut.io.rawDmem.addr.peek().litValue.toLong, dut.io.rawDmem.writeData.peek().litValue.toLong))
        dut.clock.step(1)
      }
      assert(stores.toList.sortBy(_._1) == (0 until 4).map(i => (i, 64L, 12L + i)).toList)
    }
  }
}
