// Licensed under the Solderpad Hardware License v 2.1
// See: https://solderpad.org/licenses/SHL-2.1/
package vectornyte

import chisel3._
import chisel3.util._

class VectorIssue extends Bundle {
  val instruction = UInt(32.W)
  val scalarRs1 = UInt(32.W)
}

class VectorRetire extends Bundle {
  val illegal = Bool()
  val scalarWrite = Bool()
  val scalarRd = UInt(5.W)
  val scalarData = UInt(32.W)
}

/** Original single-cycle slice with coupled issue and retirement. */
class VectorNyteSlice extends Module {
  val io = IO(new Bundle {
    val issue = Flipped(Decoupled(new VectorIssue))
    val retire = Decoupled(new VectorRetire)
    val currentVl = Output(UInt(3.W))
  })

  // VLEN=128, LMUL=1, SEW=32. Reset values are deterministic for bring-up.
  val regs = RegInit(VecInit(Seq.fill(32)(VecInit(Seq.fill(4)(0.U(32.W))))))
  val vl = RegInit(0.U(3.W))
  val vill = RegInit(true.B)

  val op = new VectorDecode(io.issue.bits.instruction)
  val legal = op.setIvli || (!vill && (op.arithmetic || op.moveXS))
  val newVl = op.nextVl(io.issue.bits.scalarRs1, vl)
  val result = op.execute(regs(op.rs1), regs(op.vs2), io.issue.bits.scalarRs1)

  io.currentVl := vl
  io.issue.ready := io.retire.ready
  io.retire.valid := io.issue.valid
  io.retire.bits.illegal := !legal
  io.retire.bits.scalarWrite := legal && op.rd =/= 0.U && (op.setIvli || op.moveXS)
  io.retire.bits.scalarRd := op.rd
  io.retire.bits.scalarData := Mux(op.setIvli, newVl, regs(op.vs2)(0))

  when(io.issue.fire && legal) {
    when(op.setIvli) {
      vl := newVl
      vill := !op.supportedVtype
    }.elsewhen(op.arithmetic) {
      for (lane <- 0 until 4) {
        when(lane.U < vl) { regs(op.rd)(lane) := result(lane) }
      }
    }
  }
}

object GenerateVectorNyteSlice extends App {
  _root_.circt.stage.ChiselStage.emitSystemVerilogFile(new VectorNyteSlice, args = Array("--target-dir", "synth"))
}
