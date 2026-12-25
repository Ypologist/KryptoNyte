package TetraNyte

import chisel3._
import chisel3.simulator.EphemeralSimulator._
import org.scalatest.flatspec.AnyFlatSpec

class TetraCacheZmmulSpec extends AnyFlatSpec {
  "TetraNyteRV32IZmmulCoreWithCache" should "write correct results for all four multiply functions" in {
    simulate(new TetraNyteRV32IZmmulCoreWithCache(cosimulate = true)) { dut =>
      val numThreads = 4
      val threadPCs = Array.fill(numThreads)(0L)
      val startPCs = Array.fill(numThreads)(0L)
      val nop = 0x00000013L

      def rType(funct3: Int, rd: Int, rs1: Int, rs2: Int): Long =
        (0x01L << 25) | (rs2.toLong << 20) | (rs1.toLong << 15) |
          (funct3.toLong << 12) | (rd.toLong << 7) | 0x33L

      // Distinct operands and addresses make a stale thread tag observable.
      def program(t: Int): Seq[Long] = Seq(
        ((0xfffL - t) << 20) | 0x93L, // addi x1,x0,-(t+1)
        0xfff00113L,                    // addi x2,x0,-1
        ((16L * t) << 20) | 0x393L      // addi x7,x0,16*t
      ) ++ (0 until 4).map(i => rType(i, 3+i, 1, 2)) ++
        (4 until 8).map(i => rType(i, i-1, 1, 2)) ++ // unsupported DIV/REM must not overwrite
        Seq(0x00302023L, 0x00402223L, 0x00502423L, 0x00602623L).map(_ | (7L << 15))

      val programs = Array.tabulate(numThreads)(program)
      def instructionFor(t: Int): Long = {
        val offset = threadPCs(t) - startPCs(t)
        if (offset < 0 || offset % 4 != 0) nop
        else programs(t).lift((offset / 4).toInt).getOrElse(nop)
      }

      dut.io.threadEnable.foreach(_.poke(true.B))
      dut.reset.poke(true.B)
      dut.clock.step(2)
      dut.reset.poke(false.B)

      for (_ <- 0 until 4) {
        dut.io.instrMem.poke(nop.U)
        dut.io.dataMemResp.poke(0.U)
        dut.clock.step()
      }
      for (t <- 0 until numThreads) {
        threadPCs(t) = dut.io.if_pc(t).peek().litValue.longValue
      }
      Array.copy(threadPCs, 0, startPCs, 0, numThreads)
      val expected = (0 until numThreads).flatMap { t =>
        val v = t + 1L
        Seq(v, 0L, 0x100000000L - v, 0xffffffffL - v).zipWithIndex.map {
          case (value, i) => (16L*t + 4*i) -> value
        }
      }.toMap
      val observed = scala.collection.mutable.Map.empty[Long, Long]

      // Round-robin scheduling gives each thread ample spacing between its
      // dependent instructions. Run past the store sequence and pipeline drain.
      for (_ <- 0 until 160) {
        val fetchThread = dut.io.fetchThread.peek().litValue.toInt
        dut.io.instrMem.poke(instructionFor(fetchThread).U)
        dut.io.dataMemResp.poke(0.U)
        dut.clock.step()

        for (t <- 0 until numThreads) {
          threadPCs(t) = dut.io.if_pc(t).peek().litValue.longValue
        }
        if (dut.io.memValid.peek().litToBoolean && dut.io.memMask.peek().litValue != 0) {
          val address = dut.io.memAddr.peek().litValue.longValue
          val data = dut.io.memWrite.peek().litValue.longValue
          assert(dut.io.memMask.peek().litValue == 15)
          assert(expected.contains(address) && !observed.contains(address))
          observed(address) = data
        }
      }

      for ((address, value) <- expected) {
        val observedText = observed.get(address).map(v => "0x" + java.lang.Long.toHexString(v)).getOrElse("missing")
        assert(observed.get(address).contains(value),
          f"store at 0x$address%08x should carry 0x$value%08x; observed $observedText%s")
      }
    }
  }
}
