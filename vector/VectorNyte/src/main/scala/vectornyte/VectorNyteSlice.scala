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

/** Single-context RVV execution slice for a future RV32 in-order hart. */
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

  val instr = io.issue.bits.instruction
  val opcode = instr(6, 0)
  val rd = instr(11, 7)
  val funct3 = instr(14, 12)
  val rs1 = instr(19, 15)
  val vs2 = instr(24, 20)
  val vm = instr(25)
  val funct6 = instr(31, 26)

  val opv = opcode === "h57".U
  val setIvli = opv && funct3 === 7.U && instr(31, 30) === 3.U
  val addVV = opv && funct3 === 0.U && funct6 === 0.U && vm
  val moveVX = opv && funct3 === 4.U && funct6 === "h17".U && vm && vs2 === 0.U
  val moveXS = opv && funct3 === 2.U && funct6 === "h10".U && vm && rs1 === 0.U
  val slideDownVI = opv && funct3 === 3.U && funct6 === "h0f".U && vm
  val legal = setIvli || (!vill && (addVV || moveVX || moveXS || slideDownVI))
  // Deliberately narrow: only e32,m1,tu,mu is implemented.
  val supportedVtype = instr(29, 20) === "h010".U
  val newVl = Mux(supportedVtype, Mux(rs1 > 4.U, 4.U, rs1), 0.U)

  io.currentVl := vl
  io.issue.ready := io.retire.ready
  io.retire.valid := io.issue.valid
  io.retire.bits.illegal := !legal
  io.retire.bits.scalarWrite := legal && rd =/= 0.U && (setIvli || moveXS)
  io.retire.bits.scalarRd := rd
  io.retire.bits.scalarData := Mux(setIvli, newVl, regs(vs2)(0))

  // No state change while downstream stalls or an illegal operation is rejected.
  when(io.issue.fire && legal) {
    when(setIvli) {
      vl := newVl(2, 0)
      vill := !supportedVtype
    }.elsewhen(addVV || moveVX || slideDownVI) {
      for (lane <- 0 until 4) {
        when(lane.U < vl) {
          val slideIndex = rs1 +& lane.U
          val slid = Mux(slideIndex < 4.U, regs(vs2)(slideIndex(1, 0)), 0.U)
          val sum = regs(vs2)(lane) + regs(rs1)(lane)
          regs(rd)(lane) := Mux(moveVX, io.issue.bits.scalarRs1, Mux(slideDownVI, slid, sum))
        }
      }
    }
  }
}

object GenerateVectorNyteSlice extends App {
  _root_.circt.stage.ChiselStage.emitSystemVerilogFile(new VectorNyteSlice, args = Array("--target-dir", "synth"))
}
