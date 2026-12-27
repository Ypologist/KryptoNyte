// Licensed under the Solderpad Hardware License v 2.1
package scabook.riscv

import chisel3._
import chisel3.util._

object X {
  def sx(x: UInt): UInt = x.asSInt.pad(64).asUInt
  def word(x: UInt): UInt = sx(x(31,0))
  def immI(i: UInt): UInt = sx(i(31,20))
  def immS(i: UInt): UInt = sx(Cat(i(31,25),i(11,7)))
  def immU(i: UInt): UInt = sx(Cat(i(31,12),0.U(12.W)))
  def immB(i: UInt): UInt = sx(Cat(i(31),i(7),i(30,25),i(11,8),false.B))
  def immJ(i: UInt): UInt = sx(Cat(i(31),i(19,12),i(20),i(30,21),false.B))
  def next(pc: UInt, inst: UInt): UInt = pc + Mux(inst(1,0) === 3.U,4.U,2.U)
  def member(x: UInt, values: Int*): Bool = values.map(n => x === n.U).reduce(_ || _)
}

// Single-cycle integer lane. Control targets use the original instruction length.
class IntegerLane extends Module {
  val io = IO(new Bundle {
    val i = Input(UInt(32.W))
    val pc = Input(UInt(64.W))
    val fall = Input(UInt(64.W))
    val a = Input(UInt(64.W))
    val b = Input(UInt(64.W))
    val legal = Output(Bool())
    val value = Output(UInt(64.W))
    val target = Output(UInt(64.W))
    val taken = Output(Bool())
  })
  import X._
  val i = io.i
  val op = i(6,0)
  val f = i(14,12)
  val wordOp = i(3)
  val reg = i(5)
  val shift = f === 1.U || f === 5.U
  val a = io.a
  val b = Mux(reg, io.b, immI(i))
  val amount = Cat(!wordOp && b(5),b(4,0))
  val sra = i(30)
  val right = Mux(wordOp, Mux(sra,word(a),a(31,0)), a)
  val cmp = MuxLookup(f(2,1),a === io.b)(Seq(
    2.U -> (a.asSInt < io.b.asSInt), 3.U -> (a < io.b))) ^ f(0)
  val result = MuxLookup(f,a + b)(Seq(
    0.U -> Mux(reg && i(30),a - b,a + b), 1.U -> (a << amount)(63,0),
    2.U -> (a.asSInt < b.asSInt).asUInt, 3.U -> (a < b).asUInt,
    4.U -> (a ^ b), 5.U -> (Cat(sra && right(63),right).asSInt >> amount).asUInt(63,0),
    6.U -> (a | b), 7.U -> (a & b)))
  val br = op === 99.U
  val jr = op === 103.U
  val j = op === 111.U
  val alu = member(op,19,27,51,59) && (!wordOp || shift || f === 0.U) &&
    Mux(reg, i(31,25) === 0.U || (i(31,25) === 32.U && member(f,0,5)),
      !shift || ((!wordOp || !i(25)) && (i(31,26) === 0.U || (i(31,26) === 16.U && f === 5.U))))
  io.legal := alu || member(op,23,55,111) || (jr && f === 0.U) || (br && !member(f,2,3))
  io.taken := j || jr || (br && cmp)
  io.target := Mux(jr,(a + immI(i)) & ~1.U(64.W),
    Mux(io.taken,io.pc + Mux(br,immB(i),immJ(i)),io.fall))
  io.value := Mux(j || jr,io.fall,Mux(op === 55.U,immU(i),
    Mux(op === 23.U,io.pc + immU(i),Mux(wordOp,word(result),result))))
}

abstract class ProductInterface(tagBits: Int) extends Module {
  val io = IO(new Bundle {
    val valid = Input(Bool())
    val kill = Input(Bool())
    val tag = Input(UInt(tagBits.W))
    val a = Input(UInt(64.W))
    val b = Input(UInt(64.W))
    val func = Input(UInt(2.W))
    val narrow = Input(Bool())
    val out = Output(Valid(UInt(64.W)))
    val dest = Output(UInt(tagBits.W))
  })
}

// Four registered cuts, one new product per cycle. All partial products
// are unsigned. Correct the upper word modulo 2^64 for each signed input.
class ProductLane(tagBits: Int) extends ProductInterface(tagBits) {
  def delay[T <: Data](v: T, n: Int): T = if (n == 0) v else delay(RegNext(v), n-1)
  val a = RegNext(io.a)
  val b = RegNext(io.b)
  val f = RegNext(io.func)
  val c = RegNext(Mux(a(63) && X.member(f,1,2),b,0.U) + Mux(b(63) && f === 1.U,a,0.U))
  val parts = for (i <- 0 until 2; j <- 0 until 2) yield
    RegNext(a(32*i+31,32*i) * b(32*j+31,32*j))
  val outer = RegNext(Cat(parts(3)-c,parts(0)))
  val middle = RegNext(parts(1) +& parts(2))
  val result = RegNext(outer + (middle << 32))
  val enable = RegInit(0.U(4.W))
  enable := Mux(io.kill,0.U,Cat(enable(2,0),io.valid))
  io.dest := delay(io.tag,4)
  io.out.valid := enable(3) && !io.kill
  io.out.bits := Mux(delay(io.narrow,4),X.word(result),
    Mux(delay(io.func,4).orR,result(127,64),result(63,0)))
}

abstract class DivisionInterface extends Module {
  val io = IO(new Bundle {
    val start = Input(Bool())
    val kill = Input(Bool())
    val a = Input(UInt(64.W))
    val b = Input(UInt(64.W))
    val narrow = Input(Bool())
    val unsigned = Input(Bool())
    val rem = Input(Bool())
    val busy = Output(Bool())
    val out = Output(Valid(UInt(64.W)))
  })
}

// Restoring division. Magnitudes fit even for MIN_INT. Divide by zero
// and MIN_INT/-1 return the specified ISA results without taking traps.
class QuotientLane extends DivisionInterface {
  val count = RegInit(0.U(7.W))
  val x = Reg(UInt(64.W))
  val y = Reg(UInt(64.W))
  val residue = Reg(UInt(64.W))
  val quotient = Reg(UInt(64.W))
  val narrow = Reg(Bool())
  val wantR = Reg(Bool())
  val negate = Reg(Bool())
  val difference = Cat(residue,x(63)) - y.pad(65)
  val positive = !difference(64)
  val q = Cat(quotient(62,0),positive)
  val r = Mux(positive,difference(63,0),Cat(residue(62,0),x(63)))
  val answer = Mux(wantR,r,q)
  val signed = Mux(negate,-answer,answer)
  io.busy := count.orR
  io.out.valid := count === 1.U && !io.kill
  io.out.bits := Mux(narrow,X.word(signed),signed)
  when(io.kill) { count := 0.U }
    .elsewhen(io.start && !io.busy) {
      def operand(v: UInt) = Mux(io.narrow,Mux(io.unsigned,v(31,0),X.word(v)),v)
      val a = operand(io.a)
      val b = operand(io.b)
      val negA = !io.unsigned && a(63)
      val negB = !io.unsigned && b(63)
      val magnitude = Mux(negA,-a,a)
      x := Mux(io.narrow,Cat(magnitude(31,0),0.U(32.W)),magnitude)
      y := Mux(negB,-b,b)
      quotient := 0.U
      residue := 0.U
      negate := Mux(io.rem,negA,(negA ^ negB) && b.orR)
      wantR := io.rem
      narrow := io.narrow
      count := Mux(io.narrow,32.U,64.U)
    }.elsewhen(io.busy) {
      x := Cat(x(62,0),false.B)
      quotient := q
      residue := r
      count := count - 1.U
    }
}
