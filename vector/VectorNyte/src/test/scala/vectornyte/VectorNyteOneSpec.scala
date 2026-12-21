// Licensed under the Solderpad Hardware License v 2.1
// See: https://solderpad.org/licenses/SHL-2.1/
package vectornyte

import chisel3.simulator.EphemeralSimulator._
import org.scalatest.flatspec.AnyFlatSpec

class VectorNyteOneSpec extends AnyFlatSpec {
  private val base = VectorNyteOne.ResetPc
  private val data = base + 0x400
  private val expected = data + 32
  private val output = data + 48
  private val signature = data + 64

  it should "run the ELF, compare all four results on core and detect a bad reference" in {
    val image = BareMetal.build("add")
    val sum = Seq(1L, 0x80000000L, 0xfffffff9L, 0L)
    val vectorWords = Seq(0x0102f357L, 0x02056087L, 0x0205e107L, 0x021101d7L, 0x020661a7L)
    assert(image(signature) == 0 && sum.indices.forall(i => image(output + i * 4) == 0))

    simulate(new VectorNyteOneSystem) { dut =>
      val sim = new OneSimulation(dut)
      val fast = sim.run(image, delayed = false)
      assert(!fast.fault && sim.word(signature) == 1)
      val run = sim.run(image, traceFile = Some("add.trace"))
      assert(!run.fault && run.stopPc == base + 0x70)
      assert(run.issued == vectorWords && run.retired == fast.retired && run.transfers == fast.transfers)
      assert(run.cycles > fast.cycles && run.rawStalls > 0 && run.blocked > 0)
      assert(run.retired.count(_ == base + 0x4c) == 4 && run.retired.last == run.stopPc)
      assert(run.transfers.filterNot(_.write).map(_.addr) ==
        (0 until 8).map(i => data + 4 * i) ++ (0 until 4).flatMap(i => Seq(output + 4 * i, expected + 4 * i)))
      val writes = sum.indices.map(i => Transfer(output + 4 * i, true, sum(i), 15))
      assert(run.transfers.filter(_.write) == writes :+ Transfer(signature, true, 1, 15))
      assert(sum.indices.map(i => sim.word(output + 4 * i)) == sum)
      assert(sim.word(signature) == 1)
      info(s"add.elf PASS in ${fast.cycles}/${run.cycles} cycles (fixed/delayed), " +
        s"${run.retired.size} retired, ${run.rawStalls} RAW stalls, ${run.blocked} blocked request cycles. " +
        "See target/one/add.trace")

      // Prove the hart (including its final loop iteration) decides pass/fail.
      val bad = sim.run(image.updated(expected + 12, 1L))
      assert(!bad.fault && bad.issued == vectorWords && bad.retired.contains(base + 0x68))
      assert(sim.word(signature) == 0xffffffffL)
    }
  }
}
