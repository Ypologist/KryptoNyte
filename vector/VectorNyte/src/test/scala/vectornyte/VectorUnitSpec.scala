// Licensed under the Solderpad Hardware License v 2.1
// See: https://solderpad.org/licenses/SHL-2.1/
package vectornyte

import chisel3._
import chisel3.simulator.EphemeralSimulator._
import org.scalatest.flatspec.AnyFlatSpec

class VectorUnitSpec extends AnyFlatSpec {
  private val setAvl = 0x01027557L // vsetvli a0,tp,e32,m1,tu,mu
  private val setMax = 0x01007557L // vsetvli a0,zero,e32,m1,tu,mu
  private val keepVl = 0x01007057L // vsetvli zero,zero,e32,m1,tu,mu
  private val set4 = 0xc1027557L   // vsetivli a0,4,e32,m1,tu,mu
  private val broadcastA = 0x5e05c0d7L
  private val broadcastB = 0x5e064157L
  private val add = 0x021101d7L
  private val readV3 = 0x423026d7L
  private val readV4 = 0x424026d7L
  private val slideLane2 = 0x3e313257L
  private val load = 0x0200e207L   // vle32.v v4,(ra)
  private val store = 0x0200e227L  // vse32.v v4,(ra)

  it should "commit exactly once, preserve tails and stop memory at the first fault" in {
    simulate(new VectorUnit) { dut =>
      val io = dut.io
      io.issue.valid.poke(false.B)
      io.retire.ready.poke(true.B)
      io.mem.req.ready.poke(false.B)
      io.mem.resp.valid.poke(false.B)
      io.mem.resp.bits.data.poke(0.U)
      io.mem.resp.bits.error.poke(false.B)
      dut.reset.poke(true.B)
      dut.clock.step(2)
      dut.reset.poke(false.B)

      def start(i: Long, scalar: Long): Unit = {
        io.stage.expect(0.U)
        io.issue.bits.instruction.poke(i.U)
        io.issue.bits.scalarRs1.poke(scalar.U)
        io.issue.valid.poke(true.B)
        io.issue.ready.expect(true.B)
        dut.clock.step()
        io.issue.valid.poke(false.B)
        io.issue.bits.instruction.poke(0.U)
        io.issue.bits.scalarRs1.poke(0.U)
        io.stage.expect(1.U)
        io.issue.ready.expect(false.B)
        io.mem.req.valid.expect(false.B)
        dut.clock.step()
        io.stage.expect(2.U)
        io.retire.valid.expect(false.B)
      }

      def retire(illegal: Boolean = false, fault: Option[Long] = None,
                 scalar: Option[(Int, Long)] = None): Unit = {
        io.stage.expect(3.U)
        io.issue.ready.expect(false.B)
        io.mem.req.valid.expect(false.B)
        io.retire.valid.expect(true.B)
        io.retire.bits.illegal.expect(illegal.B)
        io.retire.bits.fault.expect(fault.nonEmpty.B)
        fault.foreach(addr => io.retire.bits.faultAddr.expect(addr.U))
        io.retire.bits.scalarWrite.expect(scalar.nonEmpty.B)
        scalar.foreach { case (rd, value) =>
          io.retire.bits.scalarRd.expect(rd.U)
          io.retire.bits.scalarData.expect(value.U)
        }
        dut.clock.step()
        io.stage.expect(0.U)
        io.retire.valid.expect(false.B)
      }

      def run(i: Long, value: Long = 0, result: Option[Long] = None,
              illegal: Boolean = false, fault: Option[Long] = None): Unit = {
        start(i, value)
        io.mem.req.valid.expect(false.B)
        dut.clock.step()
        retire(illegal, fault, result.map(v => ((i >> 7).toInt & 31) -> v))
      }

      def beat(addr: Long, data: Long, write: Boolean = false, error: Boolean = false): Unit = {
        for (_ <- 0 until 3) {
          io.stage.expect(2.U)
          io.mem.req.valid.expect(true.B)
          io.mem.req.bits.addr.expect(addr.U)
          io.mem.req.bits.write.expect(write.B)
          io.mem.req.bits.mask.expect((if (write) 15 else 0).U)
          io.mem.req.bits.data.expect((if (write) data else 0L).U)
          io.mem.resp.ready.expect(false.B)
          dut.clock.step()
        }
        io.mem.req.ready.poke(true.B)
        dut.clock.step()
        io.mem.req.ready.poke(false.B)
        for (_ <- 0 until 1 + ((addr >> 2).toInt & 3)) {
          io.mem.req.valid.expect(false.B)
          io.mem.resp.ready.expect(true.B)
          io.retire.valid.expect(false.B)
          dut.clock.step()
        }
        io.mem.resp.bits.data.poke(data.U)
        io.mem.resp.bits.error.poke(error.B)
        io.mem.resp.valid.poke(true.B)
        io.mem.resp.ready.expect(true.B)
        dut.clock.step()
        io.mem.resp.valid.poke(false.B)
      }

      run(add, illegal = true)
      run(setAvl, 0xffffffffL, Some(4))
      run(setAvl, 2, Some(2))
      run(keepVl)
      io.currentVl.expect(2.U)
      run(setMax, result = Some(4))
      run(setAvl | 0x40000000L, 3, Some(0)) // bit 30 is reserved in vtype
      io.currentVl.expect(0.U)
      run(readV3, illegal = true)
      run(set4, result = Some(4))
      run(broadcastA, 0xffffffffL)
      run(broadcastB, 2)
      run(add)
      run(readV3, result = Some(1))
      run(add ^ (1L << 25), illegal = true)
      run(slideLane2) // initialize v4 to [1,1,0,0]
      run(readV4, result = Some(1))

      run(setAvl, 0, Some(0))
      run(load, 3)
      run(store, 3)
      run(readV4, result = Some(1))
      run(setAvl, 2, Some(2))
      run(load, 3, fault = Some(3))
      run(store, 5, fault = Some(5))
      for (bad <- Seq(load ^ (1L << 25), store | (1L << 20), load | (1L << 29), store ^ 0x1000L))
        run(bad, 0x1000, illegal = true)

      // Make all tails nonzero, then exercise only lanes 0 and 1.
      run(setMax, result = Some(4))
      run(0x5e05c257L, 77) // vmv.v.x v4,a1
      run(setAvl, 2, Some(2))
      start(load, 0x1000)
      beat(0x1000, 0xdeadbeefL)
      beat(0x1004, 0xcafebabeL)
      retire()
      start(store, 0x1100)
      beat(0x1100, 0xdeadbeefL, write = true)
      beat(0x1104, 0xcafebabeL, write = true)
      retire()

      run(setMax, result = Some(4))
      start(load, 0x2000)
      beat(0x2000, 0x12345678L)
      beat(0x2004, 0, error = true)
      retire(fault = Some(0x2004))
      start(store, 0x3000)
      beat(0x3000, 0xdeadbeefL, write = true) // failed load left lane zero untouched
      beat(0x3004, 0xcafebabeL, write = true)
      beat(0x3008, 77, write = true, error = true)
      retire(fault = Some(0x3008))

      io.retire.ready.poke(false.B)
      start(setAvl, 2)
      dut.clock.step()
      io.issue.valid.poke(true.B)
      io.issue.bits.instruction.poke(set4.U)
      for (_ <- 0 until 3) {
        io.issue.ready.expect(false.B)
        io.retire.valid.expect(true.B)
        io.retire.bits.scalarData.expect(2.U)
        io.currentVl.expect(4.U)
        dut.clock.step()
      }
      io.retire.ready.poke(true.B)
      retire(scalar = Some(10 -> 2L))
      io.issue.valid.poke(false.B)
      io.currentVl.expect(2.U)
    }
  }
}
