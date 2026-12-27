// Licensed under the Solderpad Hardware License v 2.1
package scabook.riscv

import chisel3._
import chisel3.util._
import hardfloat._

// A deliberately bounded slice of V 1.0. No private opcodes or claims
// of misa.V compliance. Vector and scalar names live in separate maps.
class VShape extends Bundle {
  val wide = Bool()
  val half = Bool()
  val vl = UInt(4.W)
  val start = UInt(4.W)
  def active(j: Int) = start <= j.U && j.U < vl
}
class VConfig extends Bundle {
  val bits = UInt(64.W)
  val vl = UInt(4.W)
  val start = UInt(4.W)
  def shape: VShape = {
    val v = Wire(new VShape)
    v.wide := bits(5,3) === 3.U
    v.half := bits(5,3) === 1.U
    v.vl := vl
    v.start := start
    v
  }
}
class VStatePort extends Bundle {
  val set = Input(Valid(new VConfig))
  val advance = Input(Valid(UInt(4.W)))
  val current = Output(new VConfig)
}
class VPort(w: Int) extends Bundle {
  val config = Output(new VShape)
  val loaded = Output(UInt(128.W))
  val enabled = Output(Bool())
  val regs = Output(Vec(32,UInt(128.W)))
  val data = Input(Vec(w,UInt(128.W)))
  // A scalar fetch can encounter a vector op at a page boundary, before
  // the wide fetch path has a certificate, or on restart with vstart>0.
  val single = Output(Valid(UInt(32.W)))
}

object Inlet {
  val times = Shoal.times ++ Seq(11,14)
  def arithmetic(i: UInt) = i(6,0) === 87.U && i(14,12) =/= 7.U
  def integer(i: UInt) = i(14,12) === 0.U
  def f(i: UInt) = i(31,26)
  def sqrt(i: UInt) = f(i) === 19.U
  def long(i: UInt) = f(i) === 32.U || sqrt(i)
  def accumulate(i: UInt) = f(i) === 44.U
  def allowed(i: UInt,fs: Bool,frm: UInt): Bool = {
    val vv = integer(i) && X.member(f(i),0,2,9,10,11)
    val vf = i(14,12) === 1.U && fs && frm <= 4.U &&
      (X.member(f(i),0,2,36,44,32) || (sqrt(i) && !i(19,15).orR))
    arithmetic(i) && i(25) && (vv || vf)
  }
  def memory(i: UInt,binary16: Boolean) = X.member(i(6,0),7,39) &&
    (X.member(i(14,12),6,7) || (binary16.B && i(14,12)===5.U)) &&
    i(31,20) === 32.U  // nf=0, mew=0, unit stride, vm=1, ordinary lumop/sumop
  def classes(op: Decoded,wide: Bool): UInt = {
    val i = op.inst
    val v = VecInit(Seq(integer(i) || X.member(f(i),0,2),f(i) === 36.U,
      accumulate(i),false.B,false.B,long(i) && !wide,long(i) && wide))
    Mux(arithmetic(i),v.asUInt,Shoal.classes(op))
  }
  // Internal controls for the shared IEEE element, never new instructions.
  def scalar(i: UInt,wide: Bool): UInt = {
    val fn = MuxLookup(f(i),0.U(5.W))(Seq(2.U -> 1.U,36.U -> 2.U,32.U -> 3.U,19.U -> 11.U))
    Cat(fn,false.B,wide,0.U(10.W),7.U(3.W),0.U(5.W),Mux(accumulate(i),67.U(7.W),83.U(7.W)))
  }
  def boxed(a: UInt,j: Int): UInt =
    Cat("hffffffff".U(32.W),a(32*j+31,32*j))
  def part(a: UInt,j: Int,wide: Bool) = if(j>=2) boxed(a,j)
    else Mux(wide,a(64*j+63,64*j),boxed(a,j))
  def merge(values: Seq[UInt],old: UInt,v: VShape) = {
    def form(bits: Int) = Cat((0 until 128/bits).reverse.map(j =>
      Mux(v.active(j),values(j)(bits-1,0),old(bits*j+bits-1,bits*j))))
    Mux(v.wide,form(64),form(32))
  }
  def flags(values: Seq[UInt],v: VShape) =
    values.zipWithIndex.map { case (x,j) => Mux(v.active(j),x,0.U) }.reduce(_ | _)
}

class InletArgs(t: Int) extends Bundle {
  val a = UInt(128.W)
  val b = UInt(128.W)
  val c = UInt(128.W)
  val inst = UInt(32.W)
  val tag = UInt(t.W)
  val shape = new VShape
  val frm = UInt(3.W)
  def vector = Inlet.arithmetic(inst)
  def code = Mux(vector,Inlet.scalar(inst,shape.wide),inst)
  def input(x: UInt,n: Int) = Mux(vector,Inlet.part(x,n,shape.wide),x(63,0))
}
class InletAnswer(t: Int) extends Bundle {
  val data = UInt(128.W)
  val flags = UInt(5.W)
  val tag = UInt(t.W)
}

// One of six physical issue/return slots. The SAME low S/D arithmetic
// element handles scalar and vector. Only the extra vector elements are
// added. High FP32-only elements contain no FP64 datapath.
class InletShort(t: Int, late: Boolean = false, binary16: Boolean = false) extends Module {
  val io = IO(new Bundle {
    val op = Input(Valid(new InletArgs(t)))
    val addend = if(late) Some(Input(UInt(128.W))) else None
    val out = Vec(3,Valid(new InletAnswer(t)))
  })
  val q = io.op.bits
  val i = q.code
  val low = Module(new ShoalElement(t,false,late)).io
  low.addend.foreach { x =>
    val v = io.addend.get
    x := Mux(ShiftRegister(q.vector,2),Inlet.part(v,0,ShiftRegister(q.shape.wide,2)),v(63,0))
  }
  low.valid := io.op.valid
  low.cancel := false.B
  // The ordinary low element supplies the common tag and output-valid
  // pipeline. When H is selected it need only decode the operation type.
  low.inst := (if(binary16) i.bitSet(26.U,false.B) else i)
  low.tag := q.tag
  low.frm := q.frm
  low.a := q.input(q.a,0)
  low.b := q.input(q.b,0)
  low.c := q.input(q.c,0)
  def higher(j: Int,e: Int,s: Int) = {
    val a = Module(new ArithmeticPipe(e,s,late)).io
    def pack(x: UInt) = recFNFromFN(e,s,x((e+s)*(j+1)-1,(e+s)*j))
    a.a := pack(q.a)
    a.b := pack(q.b)
    a.c := pack(q.c)
    a.addend.foreach(_ := pack(io.addend.get))
    a.op := Mux(i(6,0)===83.U,Cat(false.B,i(27)),i(3,2))
    a.rm := q.frm
    a.result
  }
  val half = if(binary16) {
    val narrow = Module(new DeltaShort(t,late)).io
    narrow.in := q
    narrow.addend.foreach(_ := io.addend.get)
    Some(narrow)
  } else None
  val sp = (1 until 4).map(j => higher(j,8,24))
  val dp = higher(1,11,53)
  def simple(width: Int): UInt = Cat((0 until 128/width).reverse.map { j =>
    def field(a: UInt) = a(width*(j+1)-1,width*j)
    val a = field(q.a)
    val b = field(q.b)
    MuxLookup(Inlet.f(q.inst),a+b)(Seq(2.U -> (a-b),9.U -> (a & b),10.U -> (a | b),11.U -> (a ^ b)))
  })
  val halfLogic = if(binary16) Some(ShiftRegister(simple(16),2)) else None
  val logic = ShiftRegister(Mux(q.shape.wide,simple(64),simple(32)),2)
  for((d,k) <- Shoal.short.zipWithIndex) {
    val lowOut = low.result(k)
    val z = io.out(k)
    z.valid := lowOut.valid
    z.bits.tag := lowOut.bits.tag
    val original = if(late && k==2) ShiftRegister(io.addend.get,2) else ShiftRegister(q.c,d)
    val v = ShiftRegister(q.shape,d)
    val vec = ShiftRegister(q.vector,d)
    val upper = sp.map(_(k))
    val all = lowOut.bits.data +: upper.indices.map { j =>
      if(j==0) Mux(v.wide,dp(k)(63,0),upper(j)(31,0)) else upper(j)(31,0).pad(64)
    }
    val exc = lowOut.bits.flags +: upper.indices.map { j =>
      if(j==0) Mux(v.wide,dp(k)(68,64),upper(j)(36,32)) else upper(j)(36,32)
    }
    z.bits.data := Mux(vec,Inlet.merge(all,original,v),lowOut.bits.data)
    z.bits.flags := Mux(vec,Inlet.flags(exc,v),lowOut.bits.flags)
    half.foreach { u =>
      when(ShiftRegister(Mux(q.vector,q.shape.half,q.inst(26)),d)) {
        z.bits.data := u.data(k)
        z.bits.flags := u.flags(k)
      }
    }
    if(k==0) {
      when(vec && ShiftRegister(Inlet.integer(q.inst),d)) {
        z.bits.flags := 0.U
        z.bits.data := Inlet.merge((0 until 4).map(j => Inlet.part(logic,j,v.wide)),original,v)
        halfLogic.foreach { bits =>
          when(v.half) {
            z.bits.data := Delta.merge((0 until 8).map(j => Delta.field(bits,j)),original,v)
          }
        }
      }
    }
  }
}

// Two and only two root/digit streams. Double vectors occupy both on one
// edge. Single vectors occupy both on two edges. Scalar divide and sqrt
// may intermix on the two independent ports when there is no vector pair.
class InletRoots(t: Int, binary16: Boolean = false) extends Module {
  val io = IO(new Bundle {
    val in = Input(Vec(2,Valid(new InletArgs(t))))
    val scalar = Vec(2,Vec(Delta.scalarTimes(binary16).size,Valid(new InletAnswer(t))))
    val vector = Vec(Delta.vectorTimes(binary16).size,Valid(new InletAnswer(t)))
    val busy = Output(Bool())
  })
  val first = io.in(0)
  val pair = first.valid && first.bits.vector
  // Keep both input ports occupied for every continuation. The first
  // grant alone books the final return, even if the owner later flushes.
  val phase = RegInit(0.U(2.W))
  val continuation = phase.orR
  val hold = RegEnable(first.bits,pair)
  when(pair && !first.bits.shape.wide) {
    phase := 1.U
  }.elsewhen(continuation) {
    phase := Mux(hold.shape.half && binary16.B,phase+1.U,0.U)
  }
  val group = Mux(continuation,hold,first.bits)
  val both = continuation || pair
  io.busy := continuation
  when(continuation) { assert(!io.in.map(_.valid).reduce(_ || _)) }
  when(pair) { assert(!io.in(1).valid) }
  for((d,k) <- Delta.scalarTimes(binary16).zipWithIndex) {
    val e = Seq(8,11,5)(k)
    val s = Seq(24,53,11)(k)
    val words = (0 until 2).map { j =>
      val u = io.in(j)
      val q = Mux(both,group,u.bits)
      val f = Module(new FractionPipe(e,s,d)).io
      def pack(x: UInt) = {
        val bits = if(k==2) {
          val halves = VecInit((0 until 4).map(n => Delta.field(x,n*2+j)))
          Mux(both,halves(phase),Delta.unpack(x))
        } else {
          val operand = Mux(continuation,Inlet.boxed(x,j+2),q.input(x,j))
          if(k==0) Mux(operand(63,32).andR,operand(31,0),Shoal.qnan(e,s)) else operand
        }
        rawFloatFromRecFN(e,s,recFNFromFN(e,s,bits))
      }
      f.a := pack(q.a)
      f.b := pack(q.b)
      f.sqrt := q.code(31,27)===11.U
      f.rm := Mux(q.code(14,12)===7.U,q.frm,q.code(14,12))
      val z = io.scalar(j)(k)
      val valid = u.valid && !u.bits.vector && u.bits.inst(26,25)===k.U
      z.valid := ShiftRegister(valid,d,false.B,true.B)
      z.bits.tag := ShiftRegister(u.bits.tag,d)
      z.bits.data := (if(k==0) Cat("hffffffff".U(32.W),f.result(31,0)) else if(k==2) Delta.box(f.result) else f.result(63,0))
      z.bits.flags := f.result(e+s+4,e+s)
      f.result
    }
    val result = io.vector(k)
    val delay = Delta.vectorTimes(binary16)(k)
    val beats = 128/(2*(e+s))
    val packed = (0 until beats).flatMap(b => words.map(w => ShiftRegister(w,delay-d-b)))
    val shape = ShiftRegister(first.bits.shape,delay)
    val old = ShiftRegister(first.bits.c,delay)
    val data = packed.map(w => w(e+s-1,0).pad(64)).padTo(4,0.U(64.W))
    val flags = packed.map(w => w(e+s+4,e+s))
    val v = first.bits.shape
    val same = Seq(!v.half && !v.wide,v.wide,v.half)(k)
    result.valid := ShiftRegister(pair && same,delay,false.B,true.B)
    result.bits.tag := ShiftRegister(first.bits.tag,delay)
    result.bits.data := (if(k==2) Delta.merge(data,old,shape) else Inlet.merge(data,old,shape))
    result.bits.flags := Inlet.flags(flags,shape)
  }
}
