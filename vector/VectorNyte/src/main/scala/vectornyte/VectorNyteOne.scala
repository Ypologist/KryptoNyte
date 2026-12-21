// Licensed under the Solderpad Hardware License v 2.1
// See: https://solderpad.org/licenses/SHL-2.1/
package vectornyte

import Decoders.RV32IDecode
import LoadUnit.LoadUnit
import RegFiles.RegFile2R1WMem
import chisel3._
import chisel3.util._

class PipelineTrace extends Bundle {
  val fetchPc = UInt(32.W)
  val decode = Valid(UInt(32.W))
  val execute = Valid(new Instruction)
  val memory = Valid(UInt(32.W))
  val writeback = Valid(UInt(32.W))
  val rawStall = Bool()
  val memoryStall = Bool()
  val request = Valid(new MemoryRequest)
  val accepted = Bool()
  val response = Bool()
  val vectorStall = Bool()
  val flush = Bool()
  val issue = Bool()
  val stage = UInt(2.W)
  val complete = Bool()
  val vl = UInt(3.W)
  val retire = Valid(new Instruction)
  val write = Bool()
  val data = UInt(32.W)
}

class HartStatus extends Bundle {
  val halted = Bool()
  val fault = Bool()
  val stopPc = UInt(32.W)
  val faultAddr = UInt(32.W)
}

object VectorNyteOne {
  val ResetPc = 0x80000000L
}

/** F/D/X/M/W in order. The vector unit borrows the data and writeback ports
  * only after older scalar work has drained. X holds the vector PC until completion.
  */
class VectorNyteOne extends Module {
  val io = IO(new Bundle {
    // ZeroNyte's combinational instruction interface and reset vector.
    val imem_addr = Output(UInt(32.W))
    val imem_rdata = Input(UInt(32.W))
    val mem = new MemoryPort
    val status = Output(new HartStatus)
    val trace = Output(new PipelineTrace)
  })

  val status = RegInit(0.U.asTypeOf(new HartStatus))
  io.status := status
  val pc = RegInit(VectorNyteOne.ResetPc.U(32.W))
  io.imem_addr := pc
  val d = Reg(new Instruction)
  val x = Reg(new ExecuteStage)
  val m = Reg(new MemoryStage)
  val w = Reg(new WritebackStage)
  val dValid = RegInit(false.B)
  val xValid = RegInit(false.B)
  val mValid = RegInit(false.B)
  val wValid = RegInit(false.B)

  val dec = RV32IDecode.decodeInstr(d.instr)
  val rf = Module(new RegFile2R1WMem)
  rf.io.readThreadID := 0.U
  rf.io.writeThreadID := 0.U
  rf.io.readAddrs(0) := dec.rs1
  rf.io.readAddrs(1) := dec.rs2
  val ex = Module(new ScalarExecute)
  ex.io.x := x

  val vector = Module(new VectorUnit)
  val v = vector.io
  val xVector = xValid && x.vector
  val issued = RegInit(false.B)
  v.issue.valid := xVector && !issued && !mValid && !wValid && !status.halted
  v.issue.bits.instruction := x.instr
  v.issue.bits.scalarRs1 := x.rs1
  v.retire.ready := issued
  when(v.issue.fire) { issued := true.B }
  when(v.retire.fire) { issued := false.B }
  val completion = v.retire.bits
  val vectorFault = completion.fault || completion.illegal

  // Scalar M holds its request through backpressure, then waits for exactly one
  // response (including stores). The owner cannot switch with a request pending.
  val waiting = RegInit(false.B)
  val access = mValid && (m.load || m.store)
  val req = io.mem.req
  val resp = io.mem.resp
  req.valid := Mux(issued, v.mem.req.valid, access && !waiting)
  req.bits := v.mem.req.bits
  when(!issued) {
    req.bits.addr := Cat(m.wb.value(31, 2), 0.U(2.W))
    req.bits.write := m.store
    req.bits.data := m.data
    req.bits.mask := m.mask
  }
  v.mem.req.ready := issued && req.ready
  v.mem.resp.bits := resp.bits
  v.mem.resp.valid := issued && resp.valid
  resp.ready := Mux(issued, v.mem.resp.ready, waiting)
  when(!issued && req.fire) { waiting := true.B }
  when(!issued && resp.fire) { waiting := false.B }

  val load = Module(new LoadUnit)
  load.io.addr := m.wb.value
  load.io.funct3 := m.wb.funct3
  load.io.dataIn := resp.bits.data
  val memWait = access && !resp.fire
  val memError = access && resp.fire && resp.bits.error
  val stopping = status.halted || (wValid && w.stop) || (mValid && m.wb.stop) || memError

  // W drains even when M is blocked. A fault discards X and both younger stages.
  wValid := mValid && !memWait
  when(mValid && !memWait) {
    w := m.wb
    when(m.load) { w.value := load.io.dataOut }
    when(memError) {
      w.write := false.B
      w.fault := true.B
      w.stop := true.B
    }
  }
  when(!memWait) {
    mValid := xValid && !xVector && !stopping
    m := ex.io.next
  }

  val scalarStop = wValid && w.stop
  when(scalarStop || (v.retire.fire && vectorFault)) {
    status.halted := true.B
    status.fault := Mux(scalarStop, w.fault, true.B)
    status.stopPc := Mux(scalarStop, w.pc, x.pc)
    status.faultAddr := Mux(scalarStop, w.faultAddr, Mux(completion.illegal, x.pc, completion.faultAddr))
  }
  val scalarRetire = wValid && !w.fault
  val vectorRetire = v.retire.fire && !vectorFault
  val write = (scalarRetire && w.write) || (vectorRetire && completion.scalarWrite)
  rf.io.wens(0) := write
  rf.io.writeAddrs(0) := Mux(vectorRetire, completion.scalarRd, w.rd)
  rf.io.writeData(0) := Mux(vectorRetire, completion.scalarData, w.value)

  // Conservative RAW interlock including W. No dependence on register-file
  // read-during-write behavior. Vector source indices are not scalar registers.
  val vectorOp = new VectorDecode(d.instr)
  val usesRs1 = dec.isALU || dec.isLoad || dec.isStore || dec.isBranch || dec.isJALR ||
    vectorOp.setVli || vectorOp.moveVX || vectorOp.memory
  val usesRs2 = d.opcode === RV32IDecode.OP_R || dec.isStore || dec.isBranch
  def dependsOn(rd: UInt): Bool = (usesRs1 && dec.rs1 === rd) || (usesRs2 && dec.rs2 === rd)
  val raw = dValid && ((xValid && ex.io.next.wb.write && dependsOn(x.rd)) ||
    (mValid && m.wb.write && dependsOn(m.wb.rd)) || (wValid && w.write && dependsOn(w.rd)))
  val flush = xValid && !xVector && (ex.io.redirect || ex.io.next.wb.stop)

  when(stopping) {
    xValid := false.B
    dValid := false.B
  }.elsewhen(!memWait) {
    when(xVector) {
      when(v.retire.fire) {
        xValid := false.B
        when(vectorFault) { dValid := false.B }
      }
    }.elsewhen(flush) {
      xValid := false.B
      dValid := false.B
      when(!ex.io.next.wb.stop) { pc := ex.io.target }
    }.elsewhen(raw) {
      xValid := false.B
    }.otherwise {
      xValid := dValid
      x.pc := d.pc
      x.instr := d.instr
      x.dec := dec
      x.rs1 := rf.io.readData(0)
      x.rs2 := rf.io.readData(1)
      dValid := true.B
      d.pc := pc
      d.instr := io.imem_rdata
      pc := pc + 4.U
    }
  }

  assert(!issued || (xVector && !mValid && !wValid && !waiting))
  assert(!waiting || access)
  val trace = io.trace
  trace.fetchPc := pc
  trace.decode.valid := dValid
  trace.decode.bits := d.pc
  trace.execute.valid := xValid
  trace.execute.bits.pc := x.pc
  trace.execute.bits.instr := x.instr
  trace.memory.valid := mValid
  trace.memory.bits := m.wb.pc
  trace.writeback.valid := wValid
  trace.writeback.bits := w.pc
  trace.rawStall := raw && !stopping && !xVector && !memWait && !flush
  trace.memoryStall := memWait
  trace.request.valid := req.valid
  trace.request.bits := req.bits
  trace.accepted := req.fire
  trace.response := resp.fire
  trace.vectorStall := xVector
  trace.flush := !memWait && !stopping && flush
  trace.issue := v.issue.fire
  trace.stage := v.stage
  trace.complete := v.retire.fire
  trace.vl := v.currentVl
  trace.retire.valid := scalarRetire || vectorRetire
  trace.retire.bits.pc := Mux(vectorRetire, x.pc, w.pc)
  trace.retire.bits.instr := Mux(vectorRetire, x.instr, w.instr)
  trace.write := write
  trace.data := rf.io.writeData(0)
}

object GenerateVectorNyteOne extends App {
  _root_.circt.stage.ChiselStage.emitSystemVerilogFile(new VectorNyteOne, args = Array("--target-dir", "synth"))
}
