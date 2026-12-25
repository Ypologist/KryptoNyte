// Licensed under the Solderpad Hardware License v 2.1
package scabook.riscv

import chisel3._
import chisel3.util._

/** EX1 computes independent byte sums for both possible incoming carries.
  * EX2 resolves carries, finishes the barrel shift and assembles the result.
  */
class PartialResult extends Bundle {
  val op = new Op
  val zero = Vec(4, UInt(9.W))
  val one = Vec(4, UInt(9.W))
  val carry = Bool()
  val left = UInt(32.W)
  val right = UInt(33.W)
  val amount = UInt(2.W)
  val logical = UInt(32.W)
  val lt = Vec(2, Bool())
  val eq = Vec(2, Bool())
  val link = UInt(32.W)
  val storeData = UInt(32.W)
}

object SlicedExecute {
  import RiscvOpcodes._
  def start(op: Op, a: UInt, b: UInt): PartialResult = {
    val p = Wire(new PartialResult)
    val opcode = op.inst(6, 0)
    val fn = op.c.aluOp
    val rhs = Mux(op.c.aluSrc, op.dec.imm, b)
    val fromPc = op.c.branch || opcode === JAL || opcode === AUIPC
    val lhs = Mux(opcode === LUI, 0.U, Mux(fromPc, op.pc, a))
    val sub = fn === AluOp.SUB && !op.c.branch
    val addend = Mux(op.control, op.dec.imm, rhs) ^ Fill(32, sub)
    p.op := op
    p.storeData := b
    p.link := op.pc + 4.U
    p.carry := sub
    for (k <- 0 until 4) {
      val l = lhs(8*k+7, 8*k)
      val r = addend(8*k+7, 8*k)
      p.zero(k) := l +& r
      p.one(k) := (Cat(l, true.B) +& Cat(r, true.B))(9, 1)
    }
    val low = rhs(2, 0)
    p.left := (a << low)(31, 0)
    p.right := (Cat(fn === AluOp.SRA && a(31), a).asSInt >> low).asUInt
    p.amount := rhs(4, 3)
    p.logical := Mux1H(Seq(
      (fn === AluOp.XOR) -> (a ^ rhs), (fn === AluOp.OR) -> (a | rhs),
      (fn === AluOp.AND) -> (a & rhs)))
    val signed = Mux(op.c.branch, !op.inst(13), fn === AluOp.SLT)
    val sign = Cat(signed, 0.U(15.W))
    p.lt(1) := (a(31, 16) ^ sign) < (rhs(31, 16) ^ sign)
    p.lt(0) := a(15, 0) < rhs(15, 0)
    p.eq(1) := a(31, 16) === rhs(31, 16)
    p.eq(0) := a(15, 0) === rhs(15, 0)
    p
  }

  def finish(p: PartialResult, byteWindow: Bool): Result = {
    val op = p.op
    val c = op.c
    val fn = c.aluOp
    val f = RiscvFields(op.inst)
    val less = p.lt(1) || (p.eq(1) && p.lt(0))
    val condition = Mux(f.funct3(2), less, p.eq.asUInt.andR) ^ f.funct3(0)
    val sums = Wire(Vec(4, UInt(8.W)))
    var carry = p.carry
    for (k <- 0 until 4) {
      val piece = Mux(carry, p.one(k), p.zero(k))
      sums(k) := piece(7, 0)
      carry = piece(8)
    }
    val sum = sums.asUInt
    val high = p.amount << 3
    val r = Wire(new Result)
    r.pc := op.pc
    r.inst := op.inst
    r.rd := Mux(op.writes, op.dec.rd, 0.U)
    r.data := Mux1H(Seq(
      c.jump -> p.link,
      (!c.jump && (fn === AluOp.ADD || fn === AluOp.SUB)) -> sum,
      (fn === AluOp.SLL) -> (p.left << high)(31, 0),
      (fn === AluOp.SRL || fn === AluOp.SRA) -> (p.right.asSInt >> high).asUInt(31, 0),
      (fn === AluOp.SLT || fn === AluOp.SLTU) -> less.asUInt)) | p.logical
    r.storeData := p.storeData
    r.load := c.memRead
    r.store := c.memWrite
    r.taken := c.jump || (c.branch && condition)
    r.target := Cat(sum(31, 1), false.B)
    val badTarget = r.taken && sum(1)
    val unaligned = Mux(f.funct3(1), sum(1, 0).orR, f.funct3(0) && sum(0))
    r.cause := MuxCase(Cause.none, Seq(
      (op.cause =/= Cause.none) -> op.cause,
      badTarget -> Cause.instructionMisaligned,
      (op.memory && !byteWindow && unaligned) -> Mux(c.memRead, Cause.loadMisaligned, Cause.storeMisaligned)))
    r.tval := MuxCase(sum, Seq(
      (op.cause === Cause.illegal) -> op.inst, (op.cause === Cause.ecall) -> 0.U,
      (op.cause =/= Cause.none) -> op.pc, badTarget -> r.target))
    r
  }
}
