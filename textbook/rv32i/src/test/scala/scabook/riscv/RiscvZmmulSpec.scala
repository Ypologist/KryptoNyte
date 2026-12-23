// Licensed under the Solderpad Hardware License v 2.1
// See: https://solderpad.org/licenses/SHL-2.1/
package scabook.riscv

import chisel3._
import chisel3.simulator.EphemeralSimulator._
import org.scalatest.flatspec.AnyFlatSpec
import scala.collection.mutable

/** Focused architectural regression for the Zmmul paths in RiscvPipelined. */
class RiscvZmmulSpec extends AnyFlatSpec {
  private val Base = 0x80000000L
  private val Nop  = 0x00000013L
  private val Halt = 0x0000006fL // jal x0, 0

  private def addi(rd: Int, rs1: Int, imm: Int): Long =
    (((imm.toLong & 0xfffL) << 20) | (rs1.toLong << 15) |
      (rd.toLong << 7) | 0x13L) & 0xffffffffL

  private def lui(rd: Int, upper20: Long): Long =
    (((upper20 & 0xfffffL) << 12) | (rd.toLong << 7) | 0x37L) & 0xffffffffL

  private def mul(rd: Int, rs1: Int, rs2: Int, funct3: Int): Long =
    (1L << 25) | (rs2.toLong << 20) | (rs1.toLong << 15) |
      (funct3.toLong << 12) | (rd.toLong << 7) | 0x33L

  private def lw(rd: Int, rs1: Int, imm: Int): Long =
    (((imm.toLong & 0xfffL) << 20) | (rs1.toLong << 15) |
      (2L << 12) | (rd.toLong << 7) | 0x03L) & 0xffffffffL

  private def sw(rs2: Int, rs1: Int, imm: Int): Long = {
    val bits = imm.toLong & 0xfffL
    (((bits >> 5) << 25) | (rs2.toLong << 20) | (rs1.toLong << 15) |
      (2L << 12) | ((bits & 0x1fL) << 7) | 0x23L) & 0xffffffffL
  }

  private def program(): Map[Long, Long] = {
    val words = mutable.ArrayBuffer.empty[Long]
    def emit(inst: Long): Unit = words += inst
    def pad(count: Int): Unit = (0 until count).foreach(_ => emit(Nop))

    emit(addi(1, 0, 6))       // x1 = 6
    emit(addi(2, 0, 7))       // x2 = 7
    Seq(0, 1, 4).zipWithIndex.foreach { case (nops, i) =>
      emit(addi(3, 0, 0))    // poison any result from the previous iteration
      emit(mul(3, 1, 2, 0))   // x3 = 42
      pad(nops)
      emit(addi(4, 3, 1))     // dependent result = 43
      emit(sw(4, 0, i * 4))   // verify both forwarding and store data
    }

    emit(addi(7, 0, -2))      // signed -2
    emit(addi(8, 0, -1))      // 0xffffffff
    emit(lui(12, 0x80000L))   // signed minimum 0x80000000
    emit(mul(9, 7, 12, 1))    // MULH(-2, INT_MIN) = 1
    emit(sw(9, 0, 16))
    emit(mul(10, 7, 8, 2))    // MULHSU(-2, 0xffffffff) = 0xfffffffe
    emit(sw(10, 0, 20))
    emit(mul(11, 8, 8, 3))    // MULHU(0xffffffff, 0xffffffff) = 0xfffffffe
    emit(sw(11, 0, 24))

    emit(lw(13, 0, 64))       // modeled memory word at 64 is 7
    emit(mul(13, 1, 13, 0))   // immediately consume the load in rs2
    emit(addi(14, 13, 1))
    emit(sw(14, 0, 28))       // expected 43
    emit(mul(15, 8, 8, 0))    // low word of 0xffffffff squared wraps to 1
    emit(mul(16, 12, 2, 1))   // high word of INT_MIN * 7 is -4
    emit(sw(15, 0, 32))
    emit(sw(16, 0, 36))
    emit(Halt)

    words.zipWithIndex.map { case (inst, i) => (Base + i * 4L) -> inst }.toMap
  }

  for {
    pipelinedMul <- Seq(false, true)
    forwarding   <- Seq(false, true)
  } {
    it should s"produce Zmmul results with pipelinedMul=$pipelinedMul and forwarding=$forwarding" in {
      val instructions = program()
      simulate(new RiscvPipelined(
        initPC = Base,
        enableZmmul = true,
        enableForwarding = forwarding,
        enablePipelinedMul = pipelinedMul
      )) { dut =>
        dut.io.imem.inst.poke(Nop.U)
        dut.io.dmem.readData.poke(0.U)
        dut.reset.poke(true.B)
        dut.clock.step(5)
        dut.reset.poke(false.B)

        val stores = mutable.ArrayBuffer.empty[(Long, Long)]
        var loadUseStalls = 0
        val products = mutable.ArrayBuffer.empty[Long]
        var rawStalls = 0
        var cycles = 0
        while (cycles < 180 && stores.length < 9) {
          val pc = dut.io.imem.addr.peek().litValue.toLong
          dut.io.imem.inst.poke(instructions.getOrElse(pc, Halt).U)

          val memRead = dut.io.dmem.memRead.peek().litToBoolean
          val memAddr = dut.io.dmem.addr.peek().litValue.toLong
          dut.io.dmem.readData.poke((if (memRead && memAddr == 64L) 7L else 0L).U)

          if (dut.io.instRetired.peek().litToBoolean &&
              (dut.io.inst.peek().litValue.toLong & 0xfe00007fL) == 0x02000033L) {
            assert(dut.io.regWrite.peek().litToBoolean)
            products += dut.io.aluOut.peek().litValue.toLong
          }
          if (dut.io.isLoadUseStall.peek().litToBoolean) loadUseStalls += 1
          if (dut.io.isRawStall.peek().litToBoolean) rawStalls += 1
          if (dut.io.dmem.memWrite.peek().litToBoolean) {
            stores += ((dut.io.dmem.addr.peek().litValue.toLong,
              dut.io.dmem.writeData.peek().litValue.toLong))
          }

          dut.clock.step(1)
          cycles += 1
        }

        assert(cycles < 180, "program did not reach all expected stores")
        assert(stores.toList == List(
          (0L, 43L), (4L, 43L), (8L, 43L),
          (16L, 1L), (20L, 0xfffffffeL), (24L, 0xfffffffeL), (28L, 43L),
          (32L, 1L), (36L, 0xfffffffcL)
        ))
        assert(products.toList == List(42L, 42L, 42L, 1L, 0xfffffffeL, 0xfffffffeL, 42L, 1L, 0xfffffffcL))
        assert(loadUseStalls == (if (forwarding) 1 else 0),
          s"expected one load-use stall only with forwarding, saw $loadUseStalls")
        assert(if (forwarding) rawStalls == 0 else rawStalls > 0,
          s"unexpected raw stall count $rawStalls for forwarding=$forwarding")
      }
    }
  }
}
