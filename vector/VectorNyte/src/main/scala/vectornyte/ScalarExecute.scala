// Licensed under the Solderpad Hardware License v 2.1
// See: https://solderpad.org/licenses/SHL-2.1/
package vectornyte

import ALUs.ALU32
import Decoders.RV32IDecode
import StoreUnit.StoreUnit
import chisel3._
import chisel3.util._

class Instruction extends Bundle {
  val pc = UInt(32.W)
  val instr = UInt(32.W)
  def rd: UInt = instr(11, 7)
  def funct3: UInt = instr(14, 12)
  def opcode: UInt = instr(6, 0)
  def vector: Bool = opcode === "h57".U || opcode === "h07".U || opcode === "h27".U
}

class ExecuteStage extends Instruction {
  val dec = new RV32IDecode.DecodeSignals
  val rs1 = UInt(32.W)
  val rs2 = UInt(32.W)
}

class WritebackStage extends Instruction {
  val write = Bool()
  val value = UInt(32.W)
  val stop = Bool()
  val fault = Bool()
  val faultAddr = UInt(32.W)
}

class MemoryStage extends Bundle {
  val wb = new WritebackStage
  val load = Bool()
  val store = Bool()
  val data = UInt(32.W)
  val mask = UInt(4.W)
}

/** Combinational X logic. KryptoNyte's public decoder supplies the immediate
  * and ALU op. Check reserved encodings here before permitting side effects.
  */
class ScalarExecute extends Module {
  val io = IO(new Bundle {
    val x = Input(new ExecuteStage)
    val next = Output(new MemoryStage)
    val redirect = Output(Bool())
    val target = Output(UInt(32.W))
  })

  val x = io.x
  val d = x.dec
  val f = x.funct3
  val funct7 = x.instr(31, 25)
  val base = funct7 === 0.U
  val alternate = funct7 === "h20".U
  val op = x.opcode === RV32IDecode.OP_R && (base || (alternate && (f === 0.U || f === 5.U)))
  val opImm = x.opcode === RV32IDecode.OP_I &&
    (base || (f =/= 1.U && f =/= 5.U) || (alternate && f === 5.U))
  val load = d.isLoad && (f <= 2.U || f === 4.U || f === 5.U)
  val store = d.isStore && f <= 2.U
  val branch = d.isBranch && f =/= 2.U && f =/= 3.U
  val jalr = d.isJALR && f === 0.U
  val fence = d.isFence && f === 0.U
  val ebreak = x.instr === "h00100073".U
  val legal = op || opImm || load || store || branch || d.isJAL || jalr ||
    d.isLUI || d.isAUIPC || fence || ebreak

  val alu = Module(new ALU32)
  alu.io.a := x.rs1
  alu.io.b := Mux(d.usesImm, d.imm, x.rs2)
  alu.io.opcode := d.aluOp
  val addr = alu.io.result
  val storeUnit = Module(new StoreUnit)
  storeUnit.io.addr := addr
  storeUnit.io.data := x.rs2
  storeUnit.io.storeType := f(1, 0)

  val condition = MuxLookup(f, false.B)(Seq(
    0.U -> (x.rs1 === x.rs2), 1.U -> (x.rs1 =/= x.rs2),
    4.U -> (x.rs1.asSInt < x.rs2.asSInt), 5.U -> (x.rs1.asSInt >= x.rs2.asSInt),
    6.U -> (x.rs1 < x.rs2), 7.U -> (x.rs1 >= x.rs2)
  ))
  // RV32IDecode returns B offsets in halfwords and J offsets in bytes.
  val offset = Mux(branch, d.imm << 1, d.imm)
  io.target := Mux(jalr, addr & "hfffffffe".U, x.pc + offset)
  io.redirect := d.isJAL || jalr || (branch && condition)
  val badTarget = io.redirect && io.target(1, 0) =/= 0.U
  val misaligned = (load || store) && storeUnit.io.misaligned
  val fault = !legal || badTarget || misaligned

  val wb = io.next.wb
  wb.pc := x.pc
  wb.instr := x.instr
  wb.write := !fault && x.rd =/= 0.U && (op || opImm || load || d.isLUI || d.isAUIPC || d.isJAL || jalr)
  wb.value := MuxCase(addr, Seq(
    d.isLUI -> d.imm,
    d.isAUIPC -> (x.pc + d.imm),
    (d.isJAL || jalr) -> (x.pc + 4.U)
  ))
  wb.stop := ebreak || fault
  wb.fault := fault
  wb.faultAddr := Mux(!legal, x.pc, Mux(badTarget, io.target, Mux(load || store, addr, 0.U)))
  io.next.load := load && !fault
  io.next.store := store && !fault
  io.next.data := Mux(store, storeUnit.io.memWrite, 0.U)
  io.next.mask := Mux(store, storeUnit.io.mask, 0.U)
}
