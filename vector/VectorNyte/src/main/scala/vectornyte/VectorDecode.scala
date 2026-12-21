// Licensed under the Solderpad Hardware License v 2.1
// See: https://solderpad.org/licenses/SHL-2.1/
package vectornyte

import chisel3._
import chisel3.util._

/** Shared encoding checks and lane datapath for the starter slice and One. */
class VectorDecode(instr: UInt) {
  val opcode = instr(6, 0)
  val rd = instr(11, 7)
  val funct3 = instr(14, 12)
  val rs1 = instr(19, 15)
  val vs2 = instr(24, 20)
  val vm = instr(25)
  val funct6 = instr(31, 26)

  val opv = opcode === "h57".U
  val setIvli = opv && funct3 === 7.U && instr(31, 30) === 3.U
  val setVli = opv && funct3 === 7.U && !instr(31)
  val configure = setIvli || setVli
  val addVV = opv && funct3 === 0.U && funct6 === 0.U && vm
  val moveVX = opv && funct3 === 4.U && funct6 === "h17".U && vm && vs2 === 0.U
  val moveXS = opv && funct3 === 2.U && funct6 === "h10".U && vm && rs1 === 0.U
  val slideDownVI = opv && funct3 === 3.U && funct6 === "h0f".U && vm
  val arithmetic = addVV || moveVX || slideDownVI

  // nf=mew=mop=lumop/sumop=0, vm=1, width=110.
  val unitStride32 = instr(31, 20) === "h020".U && funct3 === 6.U
  val load = opcode === "h07".U && unitStride32
  val store = opcode === "h27".U && unitStride32
  val memory = load || store

  // e32,m1,tu,mu. In vsetvli bit 30 is also part of the vtype immediate.
  val supportedVtype = instr(29, 20) === "h010".U && (setIvli || !instr(30))
  def nextVl(scalar: UInt, vl: UInt): UInt = {
    val avl = Mux(setIvli, rs1, Mux(rs1 =/= 0.U, scalar, Mux(rd === 0.U, vl, 4.U)))
    Mux(supportedVtype, Mux(avl > 4.U, 4.U, avl(2, 0)), 0.U)
  }

  def execute(a: Vec[UInt], b: Vec[UInt], scalar: UInt): Vec[UInt] = VecInit(
    (0 until 4).map { lane =>
      val index = rs1 +& lane.U
      val slid = Mux(index < 4.U, b(index(1, 0)), 0.U)
      Mux(moveVX, scalar, Mux(slideDownVI, slid, b(lane) + a(lane)))
    })
}
