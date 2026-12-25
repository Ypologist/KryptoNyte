// Licensed under the Solderpad Hardware License v 2.1
package scabook.riscv

import chisel3._
import chisel3.simulator.EphemeralSimulator._
import org.scalatest.flatspec.AnyFlatSpec
import scala.util.Random

/** Checks four independent pipelined Zmmul variants on every cycle. */
class Mul4ArithmeticSpec extends AnyFlatSpec {
  private class FourLaneCapture extends Module {
    val io = IO(new Bundle {
      val a = Input(Vec(4, UInt(32.W)))
      val b = Input(Vec(4, UInt(32.W)))
      val fn = Input(Vec(4, UInt(2.W)))
      val result = Output(Vec(4, UInt(32.W)))
    })

    for (lane <- 0 until 4) {
      val mul = Module(new LaneMultiplier)
      mul.io.a := io.a(lane)
      mul.io.b := io.b(lane)
      mul.io.fn := io.fn(lane)
      io.result(lane) := RegNext(mul.io.result)
    }
  }

  private val mask32 = (BigInt(1) << 32) - 1
  private val signBit = BigInt(1) << 31
  private val modulus32 = BigInt(1) << 32

  private def signed32(x: BigInt): BigInt =
    if (x.testBit(31)) x - modulus32 else x

  private def expected(fn: Int, a: BigInt, b: BigInt): BigInt = {
    val product = fn match {
      case 0 => a * b
      case 1 => signed32(a) * signed32(b)
      case 2 => signed32(a) * b
      case 3 => a * b
    }
    if (fn == 0) product & mask32 else (product >> 32) & mask32
  }

  it should "produce all four exact multiply results continuously" in {
    val directed = Vector(
      BigInt(0) -> BigInt(0),
      BigInt(0) -> mask32,
      mask32 -> BigInt(0),
      mask32 -> mask32,
      signBit -> BigInt(1),
      signBit -> mask32,
      mask32 -> signBit,
      signBit -> signBit,
      (signBit - 1) -> (signBit - 1),
      (signBit - 1) -> signBit,
      signBit -> (signBit - 1),
      BigInt(1) -> mask32,
      mask32 -> BigInt(1),
      BigInt(0x80000001L) -> BigInt(0x7fffffffL),
      BigInt(0x12345678L) -> BigInt(0x9abcdef0L),
      BigInt(0xffffffffL) -> BigInt(0x80000001L)
    )
    val random = new Random(0x4d554c34L)
    def randomWord(): BigInt = BigInt(32, random)
    val samples = directed ++ Vector.fill(1024 - directed.length) {
      randomWord() -> randomWord()
    }

    simulate(new FourLaneCapture) { dut =>
      val history = scala.collection.mutable.ArrayBuffer.empty[Vector[BigInt]]
      for (cycle <- 0 until samples.length + LaneMultiplier.stages - 1) {
        val operands = Vector.tabulate(4) { lane =>
          samples((cycle + lane * 5) % samples.length)
        }
        for (lane <- 0 until 4) {
          dut.io.fn(lane).poke(((lane + cycle) % 4).U)
          dut.io.a(lane).poke(operands(lane)._1.U(32.W))
          dut.io.b(lane).poke(operands(lane)._2.U(32.W))
        }
        history += Vector.tabulate(4) { lane =>
          expected((lane + cycle) % 4, operands(lane)._1, operands(lane)._2)
        }

        dut.clock.step()
        val sourceCycle = cycle - (LaneMultiplier.stages - 1)
        if (sourceCycle >= 0) {
          for (lane <- 0 until 4) {
            dut.io.result(lane).expect(history(sourceCycle)(lane).U(32.W))
          }
        }
      }
    }
  }
}
