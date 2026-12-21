// Licensed under the Solderpad Hardware License v 2.1
// See: https://solderpad.org/licenses/SHL-2.1/
package vectornyte

import chisel3._
import chisel3.util._

class MemoryRequest extends Bundle {
  val addr = UInt(32.W)
  val write = Bool()
  val data = UInt(32.W)
  val mask = UInt(4.W)
}

/** A single outstanding aligned word, with little-endian byte enables for stores. */
class MemoryPort extends Bundle {
  val req = Decoupled(new MemoryRequest)
  val resp = Flipped(Decoupled(new Bundle {
    val data = UInt(32.W)
    val error = Bool()
  }))
}

class VectorCompletion extends VectorRetire {
  val fault = Bool()
  val faultAddr = UInt(32.W)
}

/** One instruction from issue through writeback. Only memory can extend execute. */
class VectorUnit extends Module {
  val io = IO(new Bundle {
    val issue = Flipped(Decoupled(new VectorIssue))
    val retire = Decoupled(new VectorCompletion)
    val mem = new MemoryPort
    val currentVl = Output(UInt(3.W))
    val stage = Output(UInt(2.W))
  })

  val issue :: read :: execute :: writeback :: Nil = Enum(4)
  val stage = RegInit(issue)
  val regs = RegInit(VecInit(Seq.fill(32)(VecInit(Seq.fill(4)(0.U(32.W))))))
  val vl = RegInit(0.U(3.W))
  val vill = RegInit(true.B)
  io.stage := stage
  io.currentVl := vl

  val cmd = Reg(new VectorIssue)
  val op = new VectorDecode(cmd.instruction)
  val legal = op.configure || (!vill && (op.arithmetic || op.moveXS || op.memory))
  val a = Reg(Vec(4, UInt(32.W)))
  val b = Reg(Vec(4, UInt(32.W)))
  val result = Reg(Vec(4, UInt(32.W)))
  val scalar = Reg(UInt(32.W))
  val lane = RegInit(0.U(2.W))
  val waiting = RegInit(false.B)
  val fault = RegInit(false.B)

  io.issue.ready := stage === issue
  when(io.issue.fire) {
    cmd := io.issue.bits
    stage := read
  }

  when(stage === read) {
    a := regs(op.rs1)
    b := regs(Mux(op.store, op.rd, op.vs2)) // vs3 occupies the vd field
    lane := 0.U
    fault := false.B
    stage := execute
  }

  // Keep the lane (and request payload) stable until its response is consumed.
  val access = legal && op.memory && vl =/= 0.U
  val aligned = cmd.scalarRs1(1, 0) === 0.U
  val address = cmd.scalarRs1 + (lane << 2)
  io.mem.req.valid := stage === execute && access && aligned && !waiting
  io.mem.req.bits.addr := address
  io.mem.req.bits.write := op.store
  io.mem.req.bits.data := Mux(op.store, b(lane), 0.U)
  io.mem.req.bits.mask := Mux(op.store, 15.U, 0.U)
  io.mem.resp.ready := waiting

  when(stage === execute) {
    when(!access || !aligned) {
      fault := access && !aligned
      result := op.execute(a, b, cmd.scalarRs1)
      scalar := Mux(op.configure, op.nextVl(cmd.scalarRs1, vl), b(0))
      stage := writeback
    }.elsewhen(io.mem.req.fire) {
      waiting := true.B
    }.elsewhen(io.mem.resp.fire) {
      waiting := false.B
      result(lane) := io.mem.resp.bits.data
      fault := io.mem.resp.bits.error
      when(io.mem.resp.bits.error || (lane +& 1.U) === vl) {
        stage := writeback
      }.otherwise {
        lane := lane + 1.U
      }
    }
  }

  io.retire.valid := stage === writeback
  io.retire.bits.illegal := !legal
  io.retire.bits.fault := fault
  io.retire.bits.faultAddr := address
  io.retire.bits.scalarWrite := legal && op.rd =/= 0.U && (op.configure || op.moveXS)
  io.retire.bits.scalarRd := op.rd
  io.retire.bits.scalarData := scalar
  when(io.retire.fire) {
    stage := issue
    when(op.configure) {
      vl := scalar(2, 0)
      vill := !op.supportedVtype
    }.elsewhen(legal && !fault && (op.arithmetic || op.load)) {
      // No partial register update on a later lane error. Stores are acknowledged individually.
      for (i <- 0 until 4) {
        when(i.U < vl) { regs(op.rd)(i) := result(i) }
      }
    }
  }
}
