// Licensed under the Solderpad Hardware License v 2.1
package scabook.riscv

import chisel3._
import chisel3.util._
import hardfloat._

// Both scalar and packed operations use these same elements. Berkeley
// HardFloat supplies recoding, add/product, FMA primitives and rounding.
// See prepare.py for the upstream revision. Keep full precision across
// the staged recurrences and round exactly once, after all digits.
object Shoal {
  val short = Seq(2,3,4)
  val long = Seq(8,13)
  val times = short ++ long
  // One-hot completion class attached at rename. Only legal instructions
  // enter the window. All destinations still use the ordinary FP map.
  def classes(d: Decoded): UInt = {
    val fn = d.inst(31,27)
    val basic = d.op === 83.U
    val q = basic && (fn === 3.U || d.root)
    VecInit(Seq(basic && fn <= 1.U, basic && fn === 2.U, d.fusion,
      q && !d.inst(25), q && d.inst(25))).asUInt
  }
  def qnan(e: Int, s: Int): UInt =
    ((((BigInt(1)<<e)-1)<<(s-1)) | (BigInt(1)<<(s-2))).U((e+s).W)
  def finish(e: Int,s: Int,raw: RawFloat,invalid: Bool,infinite: Bool,rm: UInt): UInt = {
    val round = Module(new RoundRawFNToRecFN(e,s,0)).io
    round.in := raw
    round.invalidExc := invalid
    round.infiniteExc := infinite
    round.roundingMode := rm
    round.detectTininess := 1.U
    val out = fNFromRecFN(e,s,round.out)
    val nan = out(e+s-2,s-1).andR && out(s-2,0).orR
    Cat(round.exceptionFlags,Mux(nan,qnan(e,s),out))
  }
}

// A restoring digit recurrence. Each registered group can accept a new
// operand pair every clock, including a change from divide to square root.
// There is no per-input early exit, including zero, infinity and NaN.
class FractionPipe(e: Int, s: Int, latency: Int) extends Module {
  require((e==5 && s==11 && latency==6) || (e==8 && s==24 && latency==8) || (e==11 && s==53 && latency==13))
  val io = IO(new Bundle {
    val a = Input(new RawFloat(e,s))
    val b = Input(new RawFloat(e,s))
    val sqrt = Input(Bool())
    val rm = Input(UInt(3.W))
    val result = Output(UInt((5+e+s).W))
  })
  private val digits = s+1 // hidden, fraction, rounding position
  private val groups = latency-2
  class Digits extends Bundle {
    val root = Bool()
    val denominator = UInt(s.W)
    val radicand = UInt((digits*2).W)
    val remainder = UInt((s+4).W)
    val partial = UInt(digits.W)
  }
  val a = io.a
  val b = io.b
  val y = io.sqrt
  val x = a.sig(s-1,0)
  val den = b.sig(s-1,0)
  val leading = x < den
  val initial = Wire(new Digits)
  initial.root := y
  initial.denominator := den
  // For a square root, emit floor(sqrt(A * 2^(2s))) for A in [1,4).
  // An odd exponent contributes a factor of two to the radicand.
  initial.radicand := Mux(a.sExp(0),x << (s+2), x << (s+1))
  initial.remainder := Mux(y,0.U,Mux(leading,x << 1,x))
  initial.partial := 0.U
  def digit(in: Digits): Digits = {
    val next = WireDefault(in)
    val pair = in.radicand(2*digits-1,2*digits-2)
    val brought = Cat(in.remainder(s+1,0),pair)
    val trial = Mux(in.root,Cat(in.partial,1.U(2.W)),in.denominator)
    val top = Mux(in.root,brought,in.remainder)
    val bit = top >= trial
    val rest = Mux(bit,top-trial,top)
    next.partial := Cat(in.partial(digits-2,0),bit)
    next.radicand := in.radicand << 2
    next.remainder := Mux(in.root,rest,rest << 1)
    next
  }
  val last = (0 until groups).foldLeft(RegNext(initial)) { (state,j) =>
    val n = ((j+1)*digits)/groups - (j*digits)/groups
    RegNext((0 until n).foldLeft(state)((d,_) => digit(d)))
  }

  val neg = a.sign && !a.isNaN && !a.isZero
  val bad = Mux(y,neg,(a.isInf && b.isInf) || (a.isZero && b.isZero))
  val invalid = bad || isSigNaNRawFloat(a) || (!y && isSigNaNRawFloat(b))
  val byZero = !y && !a.isZero && !a.isInf && !a.isNaN && b.isZero
  val special = a.isNaN || (!y && b.isNaN) || bad
  val inf = !special && (a.isInf || (!y && b.isZero))
  val zero = !special && !inf && (a.isZero || (!y && b.isInf))
  val bias = BigInt(1)<<e
  val quotient = (a.sExp -& b.sExp) +& bias.S - leading.asUInt.zext
  // Saturate only beyond the representable finite range. Preserve every
  // low exponent so tininess-after-rounding and directed rounding work.
  val limit = (bias*3/2).S
  val exp = Mux(y,(a.sExp >> 1) +& (bias/2).S, Mux(quotient >= limit,limit,quotient))
  def align[T <: Data](x: T) = ShiftRegister(x,latency-1)
  val raw = Wire(new RawFloat(e,s+2))
  raw.sign := align(a.sign ^ (!y && b.sign))
  raw.isZero := align(zero)
  raw.isInf := align(inf)
  raw.isNaN := align(special)
  raw.sExp := align(exp)
  raw.sig := Cat(0.U(1.W),last.partial,last.remainder.orR)
  io.result := RegNext(Shoal.finish(e,s,raw,align(invalid),align(byZero),align(io.rm)))
}

// Short operations share an input grant but can finish together. Keep the
// three result classes separate so a younger add cannot lose a prior FMA.
class ArithmeticPipe(e: Int,s: Int,late: Boolean = false) extends Module {
  val io = IO(new Bundle {
    val a = Input(UInt((e+s+1).W))
    val b = Input(UInt((e+s+1).W))
    val c = Input(UInt((e+s+1).W))
    val op = Input(UInt(2.W))
    val addend = if(late) Some(Input(UInt((e+s+1).W))) else None
    val rm = Input(UInt(3.W))
    val result = Output(Vec(3,UInt((5+e+s).W)))
  })
  val a = rawFloatFromRecFN(e,s,io.a)
  val b = rawFloatFromRecFN(e,s,io.b)
  val add = Module(new AddRawFN(e,s)).io
  add.a := a
  add.b := b
  add.subOp := io.op(0)
  add.roundingMode := io.rm
  val mul = Module(new MulRawFN(e,s)).io
  mul.a := RegNext(a)
  mul.b := RegNext(b)
  val pre = Module(new MulAddRecFNToRaw_preMul(e,s)).io
  pre.a := (if(late) ShiftRegister(io.a,2) else io.a)
  pre.b := (if(late) ShiftRegister(io.b,2) else io.b)
  pre.c := io.addend.getOrElse(io.c)
  pre.op := (if(late) ShiftRegister(io.op,2) else io.op)
  val post = Module(new MulAddRecFNToRaw_postMul(e,s)).io
  if(late) {
    // Berkeley HardFloat MulAddRecFNToRaw_preMul sources mulAddA/B
    // directly from the two raw significands. Neither depends on C.
    val product = RegNext(RegNext(a.sig(s-1,0)) * RegNext(b.sig(s-1,0)))
    post.mulAddResult := product +& pre.mulAddC
    post.fromPreMul := pre.toPostMul
  } else {
    val sum = RegNext(pre.mulAddA) * RegNext(pre.mulAddB) +& RegNext(pre.mulAddC)
    post.mulAddResult := RegNext(sum)
    post.fromPreMul := ShiftRegister(pre.toPostMul,2)
  }
  post.roundingMode := ShiftRegister(io.rm,2)
  val paths = Seq((add.rawOut,add.invalidExc),(mul.rawOut,mul.invalidExc),(post.rawOut,post.invalidExc))
  for(((src,bad),j) <- paths.zipWithIndex) {
    val rm = ShiftRegister(io.rm,j+1)
    io.result(j) := RegNext(Shoal.finish(e,s,RegNext(src),RegNext(bad),false.B,rm))
  }
}

class ShoalAnswer(t: Int) extends Bundle {
  val data = UInt(64.W)
  val flags = UInt(5.W)
  val tag = UInt(t.W)
}

class ShoalElement(t: Int, roots: Boolean = true, late: Boolean = false) extends Module {
  val delays = if(roots) Shoal.short ++ Shoal.long else Shoal.short
  val io = IO(new Bundle {
    val valid = Input(Bool())
    val cancel = Input(Bool())
    val inst = Input(UInt(32.W))
    val frm = Input(UInt(3.W))
    val tag = Input(UInt(t.W))
    val a = Input(UInt(64.W))
    val b = Input(UInt(64.W))
    val c = Input(UInt(64.W))
    val addend = if(late) Some(Input(UInt(64.W))) else None
    val result = Vec(delays.size,Valid(new ShoalAnswer(t)))
  })
  val i = io.inst
  val rm = Mux(i(14,12)===7.U,io.frm,i(14,12))
  val ordinary = i(6,0) === 83.U
  val func = i(31,27)
  val double = i(25)
  val root = func === 11.U
  val divide = ordinary && (func===3.U || root)
  val kinds = Seq(ordinary && func <= 1.U,ordinary && func===2.U,!ordinary,
    divide && !double,divide && double)
  def precision(e: Int,s: Int): Seq[UInt] = {
    def pack(x: UInt) = recFNFromFN(e,s,if(e==8)
      Mux(x(63,32).andR,x(31,0),Shoal.qnan(e,s)) else x)
    val f = Module(new ArithmeticPipe(e,s,late)).io
    f.addend.foreach(_ := pack(io.addend.get))
    val a = pack(io.a)
    val b = pack(io.b)
    f.a := a
    f.b := b
    f.c := pack(io.c)
    f.rm := rm
    f.op := Mux(ordinary,Cat(false.B,i(27)),i(3,2))
    val extra = if(roots) {
      val q = Module(new FractionPipe(e,s,if(e==8) 8 else 13)).io
      q.a := rawFloatFromRecFN(e,s,a)
      q.b := rawFloatFromRecFN(e,s,b)
      q.sqrt := root
      q.rm := rm
      Seq(q.result)
    } else Seq.empty
    f.result.toSeq ++ extra
  }
  val single = precision(8,24).map(v => Cat(v(36,32),"hffffffff".U(32.W),v(31,0)))
  val wide = precision(11,53)
  when(io.valid && !io.cancel) {
    assert(PopCount(kinds.take(delays.size))===1.U && !i(26) && rm<=4.U)
  }
  for((delay,j) <- delays.zipWithIndex) {
    val valid = RegInit(0.U(delay.W))
    valid := Mux(io.cancel,0.U,Cat(valid(delay-2,0),io.valid && kinds(j)))
    val z = io.result(j)
    z.valid := valid(delay-1) && !io.cancel
    z.bits.tag := ShiftRegister(io.tag,delay)
    val bits = if(j<3) Mux(ShiftRegister(double,delay),wide(j),single(j))
      else if(j==3) single(3) else wide(3)
    z.bits.data := bits(63,0)
    z.bits.flags := bits(68,64)
  }
}
