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
      val setup = 0 until 0x44 by 4
      val iterations = Seq.fill(4)(0x44 to 0x5c by 4).flatten
      val finish = Seq(0x60, 0x64, 0x6c, 0x70)
      assert(run.retired == (setup ++ iterations ++ finish).map(base + _))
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

  it should "interlock both register files and flush wrong-path stores behind a stalled load" in {
    val image = BareMetal.build("hazards")
    simulate(new VectorNyteOneSystem) { dut =>
      val sim = new OneSimulation(dut)
      val run = sim.run(image, traceFile = Some("hazards.trace"))
      assert(!run.fault && run.rawStalls > 0 && run.flushes == 5) // BEQ, J, JAL, JALR, EBREAK
      val wrongPath = Set(0x34, 0x38, 0x40, 0x44).map(base + _)
      assert(!run.retired.exists(wrongPath))
      assert(run.issued.size == 12 && !run.issued.contains(image(base + 0x34)))
      assert(run.transfers.filter(_.write).map(_.addr - data) ==
        Seq(0, 16, 20, 24, 28, 32, 36, 36, 40))
      assert(run.transfers.filterNot(_.write).map(_.addr - data) == Seq(0, 0, 8, 12, 0, 0, 36, 36))
      assert(run.transfers.filter(_.write).map(_.mask) == Seq(15, 15, 15, 15, 15, 15, 2, 12, 15))
      val result = Seq(0x89abcdefL, 0L, 3L, 0x80000000L, 6L, 0L, 0x89abcdefL, 0x89abcdefL,
        7L, 0xff890100L, 7L)
      assert(result.indices.map(i => sim.word(data + 4 * i)) == result)
    }
  }

  it should "stop on the first fault without retiring it or issuing younger work" in {
    val last = base + 4092
    val sentinel = 0xfeedfaceL
    val set4 = 0xc1027057L    // vsetivli zero,4,e32,m1,tu,mu
    val broadcast = 0x5e05c0d7L // vmv.v.x v1,a1
    val load = 0x02056087L    // vle32.v v1,(a0)
    val store = 0x020560a7L   // vse32.v v1,(a0)
    val prefix = Seq(0x80001537L, 0xffc50513L, 0x02a00593L, set4, broadcast) // a0=last, a1=42
    val younger = Seq(0x00052023L, store, 0x00100073L) // sw zero,0(a0), vse32.v, ebreak

    simulate(new VectorNyteOneSystem) { dut =>
      val sim = new OneSimulation(dut)
      def check(instruction: Long, addr: Long, vector: Boolean = false, misalign: Boolean = false,
                reads: Seq[Long] = Nil, writes: Seq[Long] = Nil): Unit = {
        val setup = if (misalign) prefix.updated(1, 0xffd50513L) else prefix
        val program = setup ++ Seq(instruction) ++ younger
        val image = program.indices.map(i => (base + 4 * i) -> program(i)).toMap + (last -> sentinel)
        val run = sim.run(image)
        withClue(f"instruction $instruction%08x: ") {
          assert(run.fault && run.stopPc == base + setup.length * 4 && run.faultAddr == addr)
          assert(run.retired == setup.indices.map(i => base + 4 * i))
          assert(run.issued == setup.takeRight(2) ++ Option.when(vector)(instruction))
          assert(run.transfers.filter(_.write).map(_.addr) == writes)
          assert(run.transfers.filterNot(_.write).map(_.addr) == reads)
          assert(sim.word(last) == (if (writes.contains(last)) 42L else sentinel))
        }
      }
      check(load, last + 4, vector = true, reads = Seq(last, last + 4))
      check(store, last + 4, vector = true, writes = Seq(last, last + 4))
      check(load, last + 1, vector = true, misalign = true)
      check(store, last + 1, vector = true, misalign = true)
      check(0x00252283L, last + 2) // lw t0,2(a0)
      check(0x00b511a3L, last + 3) // sh a1,3(a0)
      check(0x00452283L, last + 4, reads = Seq(last + 4)) // lw t0,4(a0)
      check(0x00b52223L, last + 4, writes = Seq(last + 4)) // sw a1,4(a0)
      val faultPc = base + prefix.length * 4
      check(0x00000163L, faultPc + 2) // taken BEQ to an unaligned instruction
      check(0x020002b3L, faultPc) // MUL without M
      check(0x02001293L, faultPc) // reserved SLLI
      check(0x00000073L, faultPc) // ECALL
      check(load ^ (1L << 25), faultPc, vector = true) // masked load
    }
  }
}
