// Licensed under the Solderpad Hardware License v 2.1
package scabook.riscv

import chisel3._
import chisel3.util._

/** One architectural context. Only MEM may use the data port,
  * retire or report an exception. Keep the teaching comparators separate.
  */
class RiscvCycle(zmmul: Boolean = false) extends Module {
  val io = IO(new CoreIO(1))
  val fetchPc = RegInit("h80000000".U(32.W))
  val packetPc = Reg(UInt(32.W))
  val d = Reg(new FetchWord)
  val filled = RegInit(false.B)
  val registers = RegInit(VecInit(Seq.fill(32)(0.U(32.W))))
  val x = Reg(new Operands)
  val xv = RegInit(false.B)
  val y = Reg(new PartialResult)
  val yv = RegInit(false.B)
  val m = Reg(new Result)
  val mv = RegInit(false.B)
  val halted = RegInit(false.B)
  val trap = RegInit(0.U.asTypeOf(new Trap))
  io.halted := halted
  io.trap := trap
  io.fetchPc := fetchPc

  val request = mv && m.memory && m.cause === Cause.none
  val loadData = Access(io.mem, request, m, io.byteWindow)
  val waitMem = request && !io.mem.ready
  val stop = mv && (m.cause =/= Cause.none || (request && io.mem.ready && io.mem.error))
  val result = SlicedExecute.finish(y, io.byteWindow)
  if (zmmul) {
    val product = ScalarProduct.split(x.op.inst, x.a, x.b, !waitMem)
    when(ScalarProduct.accepts(y.op.inst)) { result.data := product }
  }
  val redirect = yv && result.taken && result.cause === Cause.none
  val kill = redirect || stop
  val wb = io.retire(0)
  wb.valid := mv && !stop && !waitMem
  wb.pc := m.pc
  wb.inst := m.inst
  wb.rd := m.rd
  wb.data := Mux(m.load, loadData, m.data)
  wb.taken := m.taken
  when(wb.valid && wb.rd =/= 0.U) { registers(wb.rd) := wb.data }
  when(stop) {
    halted := true.B
    trap.pc := m.pc
    trap.cause := Mux(request, Mux(m.load, Cause.loadAccess, Cause.storeAccess), m.cause)
    trap.tval := MuxLookup(m.cause, m.data)(Seq(
      Cause.instructionMisaligned -> m.target, Cause.illegal -> m.inst,
      Cause.instructionAccess -> m.pc, Cause.breakpoint -> m.pc, Cause.ecall -> 0.U))
  }

  // EX2 has priority over an older MEM producer of the same name.
  // A load in either execute stage must wait for the acknowledged data.
  // No result travels through a bypass mux and EX1 on the same edge.
  val op = Scalar.decode(packetPc, d, zmmul)
  def read(rs: UInt): UInt = {
    val old = Mux(mv && m.rd =/= 0.U && m.rd === rs, wb.data, registers(rs))
    Mux(yv && y.op.writes && y.op.dec.rd === rs, result.data, old)
  }
  val early = xv && x.op.writes && op.reads(x.op.dec.rd)
  val late = yv && y.op.writes && op.reads(y.op.dec.rd)
  val hazard = early || (late && y.op.c.memRead)
  val loadUse = (early && x.op.c.memRead) || (late && y.op.c.memRead)
  val stall = filled && hazard
  val issue = filled && !stall && !waitMem && !kill && !halted
  io.issued := issue
  io.block := MuxCase(Block.full, Seq(
    (halted || stop) -> Block.stop, waitMem -> Block.waitMem, redirect -> Block.redirect,
    !filled -> Block.fill, loadUse -> Block.loadUse, hazard -> Block.raw))

  when(!waitMem) {
    // A redirect must itself reach MEM. An older exception cancels it.
    mv := yv && !stop
    yv := xv && !kill
    y := SlicedExecute.start(x.op, x.a, x.b)
    m := result
    xv := issue
    x.op := op
    x.a := read(op.dec.rs1)
    x.b := read(op.dec.rs2)
    when(!stall) {
      d := io.fetch(0)
      packetPc := fetchPc
    }
    when(kill) {
      fetchPc := result.target
      filled := false.B
    }.elsewhen(!stall && !halted) {
      fetchPc := fetchPc + 4.U
      filled := true.B
    }
  }
  assert(registers(0) === 0.U)
  assert(!halted || (!mv && !yv && !xv))
}

object GenerateCycle extends App {
  require(args.isEmpty || args.toList == List("zmmul"))
  _root_.circt.stage.ChiselStage.emitSystemVerilogFile(
    new RiscvCycle(args.nonEmpty),
    args = Array("--target-dir", if (args.nonEmpty) "generated/zmmul/issuecycle" else "generated/cycle"),
    firtoolOpts = Array("--disable-all-randomization", "--strip-debug-info",
      "--lowering-options=disallowLocalVariables,disallowPackedArrays"))
}
