// Licensed under the BSD 3-Clause License.
package OctoNyte

import chisel3._
import chisel3.simulator.EphemeralSimulator._
import org.scalatest.flatspec.AnyFlatSpec

class OctoCacheZmmulSpec extends AnyFlatSpec {
  it should "return the corresponding signed product to every enabled context after a refill" in {
    simulate(new OctoNyteRV32IZmmulCoreWithCache(cosimulate = true)) { dut =>
      val io = dut.io
      val oneLine = (Seq(0xfff00293L, 0xfff00313L, 0x02628033L) ++ // x5 = x6 = -1, MUL x0,x5,x6
        (0 to 3).map(fn => 0x02628033L | (fn << 12) | ((fn + 1) << 7)) ++
        (4 to 7).map(fn => 0x02628033L | (fn << 12) | ((fn - 3) << 7)))
        .padTo(16, 0x13L).zipWithIndex.map { case (v, i) => BigInt(v) << (32 * i) }.sum
      val nopLine = (0 until 16).map(i => BigInt(0x13) << (i * 32)).sum
      io.threadEnable.foreach(_.poke(true.B))
      io.dataMemResp.poke(0.U)
      io.mem.req.ready.poke(true.B)
      io.mem.resp.valid.poke(false.B)
      io.mem.resp.bits.data.poke(0.U)
      dut.reset.poke(true.B)
      dut.clock.step(2)
      dut.reset.poke(false.B)
      var pending = Option.empty[BigInt]
      var refills = 0
      for (_ <- 0 until 164) {
        io.mem.resp.valid.poke(pending.nonEmpty.B)
        io.mem.resp.bits.data.poke(pending.getOrElse(BigInt(0)).U)
        if (pending.nonEmpty && io.mem.resp.ready.peek().litToBoolean) pending = None
        if (io.mem.req.valid.peek().litToBoolean) {
          assert(pending.isEmpty)
          val addr = io.mem.req.bits.addr.peek().litValue
          pending = Some(if (addr == 0x80000000L) oneLine else nopLine)
          refills += 1
        }
        io.memMask.expect(0.U)
        dut.clock.step()
      }
      assert(refills >= 1)
      for (regs <- io.debugRegs01234) {
        Seq(0L, 1L, 0L, 0xffffffffL, 0xfffffffeL).zipWithIndex.foreach {
          case (value, i) => regs(i).expect(value.U)
        }
      }
    }
  }
}
