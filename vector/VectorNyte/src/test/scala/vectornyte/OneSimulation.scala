// Licensed under the Solderpad Hardware License v 2.1
// See: https://solderpad.org/licenses/SHL-2.1/
package vectornyte

import chisel3._
import chisel3.simulator.EphemeralSimulator._
import java.nio.charset.StandardCharsets
import java.nio.file.Files

case class Transfer(addr: Long, write: Boolean, data: Long, mask: Long)
case class Run(cycles: Int, issued: Vector[Long], retired: Vector[Long], transfers: Vector[Transfer],
               rawStalls: Int, blocked: Int, flushes: Int, fault: Boolean, stopPc: Long, faultAddr: Long)

/** A reset-time loader and passive cycle monitor for the Chisel scratchpad system. */
class OneSimulation(dut: VectorNyteOneSystem) {
  private val io = dut.io
  private val t = io.trace
  private def value(signal: UInt): Long = signal.peek().litValue.toLong
  private def high(signal: Bool): Boolean = signal.peek().litToBoolean
  private def pc(addr: Long): String = f"${addr - VectorNyteOne.ResetPc}%03x"
  private def slot(valid: Bool, addr: UInt): String = if (high(valid)) pc(value(addr)) else "  -"

  // Labels for the two fixtures. Execution and all state transitions are in hardware.
  private def mnemonic(word: Long): String = (word & 0x707f).toInt match {
    case 0x6007 => "vle32.v"
    case 0x6027 => "vse32.v"
    case 0x7057 => if ((word >> 31) == 0) "vsetvli" else "vsetivli"
    case 0x0057 => "vadd.vv"
    case 0x4057 => "vmv.v.x"
    case 0x2057 => "vmv.x.s"
    case _ => "?"
  }

  def word(addr: Long): Long = {
    io.host.addr.poke(addr.U)
    value(io.host.rdata)
  }

  def run(image: Map[Long, Long], delayed: Boolean = true, traceFile: Option[String] = None): Run = {
    dut.reset.poke(true.B)
    io.allowRequest.poke(false.B)
    io.extraCycles.poke(0.U)
    io.host.write.poke(false.B)
    io.host.addr.poke(0.U)
    io.host.wdata.poke(0.U)
    dut.clock.step(2)
    io.host.write.poke(true.B)
    for ((addr, data) <- image.toSeq.sortBy(_._1)) {
      io.host.addr.poke(addr.U)
      io.host.wdata.poke(data.U)
      dut.clock.step()
    }
    io.host.write.poke(false.B)
    dut.reset.poke(false.B)

    val log = new StringBuilder("PCs are byte offsets from 80000000. A dash marks a bubble.\n" +
      "cycle   F   D   X   M   W  vector    mnemonic word      vl  stall/redirect  data port                  retire\n")
    val issued = Vector.newBuilder[Long]
    val retired = Vector.newBuilder[Long]
    val transfers = Vector.newBuilder[Transfer]
    var cycle, raw, blocked, flushes = 0
    var outstanding = false
    var held = Option.empty[Transfer]
    var frozen = Option.empty[(Long, String, Long)]
    var previous = 0
    var busyCycles = 0
    while (!high(io.status.halted) && cycle < 2000) {
      io.allowRequest.poke((!delayed || cycle % 5 >= 2).B)
      io.extraCycles.poke((if (delayed) cycle % 4 else 0).U)
      val request = t.request.bits
      val req = Option.when(high(t.request.valid)) {
        Transfer(value(request.addr), high(request.write), value(request.data), value(request.mask))
      }
      assert(held.isEmpty || held == req, s"request changed while blocked at cycle $cycle")
      held = req.filter(_ => !high(t.accepted))
      if (held.nonEmpty) blocked += 1
      req.foreach { r =>
        assert(!outstanding && (r.addr & 3) == 0)
        if (!r.write) assert(r.data == 0 && r.mask == 0)
      }
      if (high(t.accepted)) {
        transfers += req.get
        outstanding = true
      }
      if (high(t.response)) {
        assert(outstanding)
        outstanding = false
      }

      val issue = high(t.issue)
      val complete = high(t.complete)
      val stage = value(t.stage).toInt
      val instruction = value(t.execute.bits.instr)
      val front = (value(t.fetchPc), slot(t.decode.valid, t.decode.bits), value(t.execute.bits.pc))
      if (issue) {
        assert(frozen.isEmpty && stage == 0 && !outstanding)
        assert(!high(t.memory.valid) && !high(t.writeback.valid))
        issued += instruction
        frozen = Some(front)
        busyCycles = 0
      }
      if (frozen.nonEmpty) {
        assert(frozen.contains(front) && high(t.execute.valid) && high(t.vectorStall))
        assert(!high(t.memory.valid) && !high(t.writeback.valid))
        assert(!high(t.retire.valid) || complete)
        if (!issue) {
          assert(stage == previous + 1 || (previous == 2 && stage == 2))
        }
        busyCycles += 1
      } else assert(stage == 0)
      assert(complete == (stage == 3))
      if (complete) {
        assert(!outstanding)
        if ((instruction & 0x7f) == 0x57) assert(busyCycles == 4)
        frozen = None
      }
      previous = stage
      if (high(t.retire.valid)) retired += value(t.retire.bits.pc)
      if (high(t.rawStall)) raw += 1
      if (high(t.flush)) flushes += 1

      if (traceFile.nonEmpty) {
        val x = slot(t.execute.valid, t.execute.bits.pc)
        val m = slot(t.memory.valid, t.memory.bits)
        val w = slot(t.writeback.valid, t.writeback.bits)
        val phase = Seq("issue", "read", "execute", "writeback")(stage)
        val vector = if (issue || stage != 0) f"$phase%-9s ${mnemonic(instruction)}%-8s $instruction%08x" else "-"
        val reason = if (high(t.flush)) "flush" else if (high(t.memoryStall)) "scalar memory"
          else if (high(t.rawStall)) "RAW" else if (!high(t.vectorStall)) "-"
          else if (!issue && stage == 0) "drain" else "vector hold"
        val bus = req.map { r =>
          val action = if (r.write) f"W ${r.addr}%08x=${r.data}%08x" else f"R ${r.addr}%08x"
          if (held.nonEmpty) s"block $action" else action
        }.getOrElse(if (high(t.response)) "response" else if (outstanding) "wait" else "-")
        val rd = (value(t.retire.bits.instr) >> 7) & 31
        val write = if (high(t.write)) f" x$rd%d=${value(t.data)}%08x" else ""
        val retire = slot(t.retire.valid, t.retire.bits.pc) + write
        log.append(f"$cycle%5d ${pc(front._1)} ${front._2} $x $m $w  $vector%-27s ${value(t.vl)}%2d  " +
          f"$reason%-14s  $bus%-26s $retire\n")
      }
      dut.clock.step()
      cycle += 1
    }
    traceFile.foreach(name => Files.write(BareMetal.target.resolve(name), log.toString.getBytes(StandardCharsets.UTF_8)))
    assert(high(io.status.halted), s"timeout after $cycle cycles at ${pc(value(t.fetchPc))}")
    assert(frozen.isEmpty && held.isEmpty && !outstanding)
    for (_ <- 0 until 4) {
      io.status.halted.expect(true.B)
      t.retire.valid.expect(false.B)
      t.issue.expect(false.B)
      t.request.valid.expect(false.B)
      dut.clock.step()
    }
    Run(cycle, issued.result(), retired.result(), transfers.result(), raw, blocked, flushes,
      high(io.status.fault), value(io.status.stopPc), value(io.status.faultAddr))
  }
}
