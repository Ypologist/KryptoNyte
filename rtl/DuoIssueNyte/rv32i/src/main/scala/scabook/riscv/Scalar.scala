// Licensed under the Solderpad Hardware License v 2.1
package scabook.riscv

import chisel3._
import chisel3.util._

/** Synchronous exceptions use RISC-V cause numbers. No privileged trap handler. */
object Cause {
  val none = 15.U(4.W)
  val instructionMisaligned = 0.U(4.W)
  val instructionAccess = 1.U(4.W)
  val illegal = 2.U(4.W)
  val breakpoint = 3.U(4.W)
  val loadMisaligned = 4.U(4.W)
  val loadAccess = 5.U(4.W)
  val storeMisaligned = 6.U(4.W)
  val storeAccess = 7.U(4.W)
  val ecall = 11.U(4.W)
}

class FetchWord extends Bundle {
  val inst = UInt(32.W)
  val error = Bool()
}

class Op extends Bundle {
  val pc = UInt(32.W)
  val inst = UInt(32.W)
  val cause = UInt(4.W)
  val dec = new DecodedInstruction
  val useA = Bool()
  val useB = Bool()
  def c = dec.control
  def writes: Bool = c.regWrite && dec.rd =/= 0.U
  def memory: Bool = c.memRead || c.memWrite
  def control: Bool = c.branch || c.jump
  def reads(rd: UInt): Bool = (useA && dec.rs1 === rd) || (useB && dec.rs2 === rd)
}

class Operands extends Bundle {
  val op = new Op
  val a = UInt(32.W)
  val b = UInt(32.W)
}

class Result extends Bundle {
  val pc = UInt(32.W)
  val inst = UInt(32.W)
  val rd = UInt(5.W) // zero also denotes no architectural write
  val data = UInt(32.W) // effective byte address for a memory operation
  val storeData = UInt(32.W)
  val load = Bool()
  val store = Bool()
  val taken = Bool()
  val target = UInt(32.W)
  val cause = UInt(4.W)
  val tval = UInt(32.W)
  def memory: Bool = load || store
}

object Scalar {
  /** The book decoder also supports M encodings. Qualify all RV32I functions
    * here and distinguish operand fields from unused bits and immediates.
    */
  def decode(pc: UInt, word: FetchWord): Op = {
    import RiscvOpcodes._
    val decoder = Module(new RiscvDecoder)
    decoder.io.inst := word.inst
    val op = Wire(new Op)
    op.pc := pc
    op.inst := word.inst
    op.dec := decoder.io.decoded
    val f = RiscvFields(word.inst)
    val c = op.c
    val r = f.opcode === OP
    val i = f.opcode === OP_IMM
    val jalr = f.opcode === JALR
    val base = f.funct7 === 0.U
    val alt = f.funct7 === 32.U
    val fn = f.funct3
    val legal = (r && (base || (alt && (fn === 0.U || fn === 5.U)))) ||
      (i && (base || (fn =/= 1.U && fn =/= 5.U) || (alt && fn === 5.U))) ||
      (c.memRead && (fn <= 2.U || fn === 4.U || fn === 5.U)) ||
      (c.memWrite && fn <= 2.U) || (c.branch && fn =/= 2.U && fn =/= 3.U) ||
      (jalr && fn === 0.U) || f.opcode === JAL || f.opcode === AUIPC || f.opcode === LUI ||
      (f.opcode === "h0f".U && fn === 0.U) // FENCE on the ordered direct port
    op.useA := r || i || c.memRead || c.memWrite || c.branch || jalr
    op.useB := r || c.memWrite || c.branch
    op.cause := MuxCase(Cause.none, Seq(
      word.error -> Cause.instructionAccess,
      (word.inst === "h00100073".U) -> Cause.breakpoint,
      (word.inst === "h00000073".U) -> Cause.ecall,
      !legal -> Cause.illegal
    ))
    op
  }

  def execute(op: Op, a: UInt, b: UInt, byteWindow: Bool, parallel: Boolean = false): Result = {
    import RiscvOpcodes._
    val f = RiscvFields(op.inst)
    val c = op.c
    val alu = Module(new RiscvALU(enableZmmul = false))
    alu.io.aluOp := c.aluOp
    alu.io.opA := Mux(f.opcode === LUI, 0.U, Mux(f.opcode === AUIPC, op.pc, a))
    alu.io.opB := Mux(c.aluSrc, op.dec.imm, b)
    val addr = alu.io.result
    // In the timing variants, form exception addresses and branch
    // comparisons directly. The ALU's final result selector is too late
    // to feed a second comparison and the fault-value multiplexer.
    val effective = if (parallel) a + op.dec.imm else addr
    val condition = if (parallel) {
      val fn = f.funct3
      val test = Mux(fn(2), Mux(fn(1), a < b, a.asSInt < b.asSInt), a === b)
      test ^ fn(0)
    } else MuxLookup(f.funct3, false.B)(Seq(
      0.U -> alu.io.zero, 1.U -> !alu.io.zero, 4.U -> alu.io.lessThan,
      5.U -> !alu.io.lessThan, 6.U -> alu.io.lessThanU, 7.U -> !alu.io.lessThanU))
    val res = Wire(new Result)
    res.pc := op.pc
    res.inst := op.inst
    res.rd := Mux(op.writes, op.dec.rd, 0.U)
    res.data := Mux(c.jump, op.pc + 4.U, addr)
    res.storeData := b
    res.load := c.memRead
    res.store := c.memWrite
    res.taken := c.jump || (c.branch && condition)
    res.target := Mux(f.opcode === JALR, effective & "hfffffffe".U, op.pc + op.dec.imm)
    val badTarget = res.taken && res.target(1)
    val badAddress = op.memory && !byteWindow && Mux(f.funct3(1), effective(1, 0).orR, f.funct3(0) && effective(0))
    res.cause := MuxCase(Cause.none, Seq(
      (op.cause =/= Cause.none) -> op.cause,
      badTarget -> Cause.instructionMisaligned,
      badAddress -> Mux(c.memRead, Cause.loadMisaligned, Cause.storeMisaligned)))
    res.tval := MuxCase(effective, Seq(
      (op.cause === Cause.illegal) -> op.inst,
      (op.cause === Cause.ecall) -> 0.U,
      (op.cause =/= Cause.none) -> op.pc,
      badTarget -> res.target))
    res
  }
}

class DataPort extends Bundle {
  val valid = Output(Bool())
  val addr = Output(UInt(32.W))
  val mask = Output(UInt(4.W))
  val wdata = Output(UInt(32.W))
  val ready = Input(Bool())
  val error = Input(Bool())
  val rdata = Input(UInt(32.W))
}

/** One little-endian access using the selected scratchpad contract. Stores take effect only on
  * valid && ready && !error. A zero byte mask denotes a read.
  */
object Access {
  def apply(port: DataPort, valid: Bool, result: Result, byteWindow: Bool): UInt = {
    val offset = Mux(byteWindow, 0.U, result.data(1, 0))
    val shift = offset << 3
    val size = result.inst(13, 12)
    val lanes = Mux(size === 0.U, 1.U, Mux(size === 1.U, 3.U, 15.U))
    port.valid := valid
    port.addr := Mux(byteWindow, result.data, result.data & "hfffffffc".U)
    port.mask := Mux(result.store, (lanes << offset)(3, 0), 0.U)
    port.wdata := Mux(result.store, (result.storeData << shift)(31, 0), 0.U)
    val data = port.rdata >> shift
    val signed = !result.inst(14)
    MuxLookup(size, data)(Seq(
      0.U -> Cat(Fill(24, signed && data(7)), data(7, 0)),
      1.U -> Cat(Fill(16, signed && data(15)), data(15, 0))))
  }
}
