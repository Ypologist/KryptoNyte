// Licensed under the Solderpad Hardware License v 2.1
package scabook.riscv

import chisel3._
import chisel3.util._
import hardfloat._

// Standard F/D wrapper around Berkeley HardFloat (see prepare.py).
// recoded values never cross the register-file or retirement boundary.
class FloatingLane(pipeline: Boolean = false, externalFma: Boolean = false) extends Module {
  // With an external tagged pipeline the caller handles the arithmetic group.
  require(!externalFma || !pipeline)
  val io = IO(new Bundle {
    val start = Input(Bool())
    val inst = Input(UInt(32.W))
    val a = Input(UInt(64.W))
    val b = Input(UInt(64.W))
    val c = Input(UInt(64.W))
    val x = Input(UInt(64.W))
    val frm = Input(UInt(3.W))
    val legal = Output(Bool())
    val done = Output(Bool())
    val toInt = Output(Bool())
    val result = Output(UInt(64.W))
    val flags = Output(UInt(5.W))
  })
  val i = io.inst
  val f = i(31,27)
  val f3 = i(14,12)
  val rs2 = i(24,20)
  val rm = Mux(f3 === 7.U,io.frm,f3)
  val fused = X.member(i(6,0),67,71,75,79)
  val ordinary = i(6,0) === 83.U
  val double = i(25)
  val legal = (rm <= 4.U && (fused || (ordinary && (
    X.member(f,0,1,2,3) || (f === 11.U && rs2 === 0.U) ||
    (f === 8.U && rs2 === (!double).asUInt) || (X.member(f,24,26) && rs2 < 4.U))))) ||
    (ordinary && ((X.member(f,4,20) && f3 <= 2.U) || (f === 5.U && f3 < 2.U) ||
      (f === 28.U && f3 < 2.U && rs2 === 0.U) || (f === 30.U && f3 === 0.U && rs2 === 0.U)))
  io.legal := legal && !i(26)
  io.toInt := ordinary && X.member(f,20,24,28)
  val longOp = ordinary && X.member(f,3,11)
  val waiting = RegInit(false.B)
  val ready = WireDefault(false.B)
  val start = io.start && !waiting && io.legal
  val divDone = WireDefault(false.B)
  when(start && longOp && ready) { waiting := true.B }
  when(divDone) { waiting := false.B }
  io.done := Mux(longOp,divDone,io.start)
  io.result := 0.U
  io.flags := 0.U
  def nan(e: Int, s: Int): UInt = ((((BigInt(1) << e) - 1) << (s-1)) | (BigInt(1) << (s-2))).U((e+s).W)
  def single(x: UInt): UInt = Mux(x(63,32).andR,x(31,0),nan(8,24))
  for ((e,s) <- Seq((8,24),(11,53))) {
    val w = e+s
    val selected = double === (w == 64).B
    def raw(v: UInt): UInt = if (w == 64) v else single(v)
    def box(v: UInt): UInt = if (w == 64) v else Cat("hffffffff".U(32.W),v)
    def rec(v: UInt): UInt = recFNFromFN(e,s,v)
    def normal(v: UInt): UInt = fNFromRecFN(e,s,v)
    def isnan(v: UInt): Bool = v(w-2,s-1).andR && v(s-2,0).orR
    def canonical(v: UInt): UInt = Mux(isnan(v),nan(e,s),v)
    val a = raw(io.a)
    val b = raw(io.b)
    val c = raw(io.c)
    val one = (((BigInt(1) << (e-1))-1) << (s-1)).U(w.W)
    val add = ordinary && X.member(f,0,1)
    val signedZero = Cat(a(w-1)^b(w-1),0.U((w-1).W))
    val m = Module(new MulAddRecFN(e,s)).io
    m.op := Mux(fused,i(3,2),Cat(false.B,add && f(0)))
    m.a := rec(a)
    m.b := rec(Mux(add,one,b))
    m.c := rec(Mux(fused,c,Mux(add,b,signedZero)))
    m.roundingMode := rm
    m.detectTininess := 1.U
    val d = Module(new DivSqrtRecFN_small(e,s,0)).io
    d.inValid := start && selected && longOp
    d.a := rec(a)
    d.b := rec(b)
    d.sqrtOp := f === 11.U
    d.roundingMode := rm
    d.detectTininess := 1.U
    val cmp = Module(new CompareRecFN(e,s)).io
    cmp.a := rec(a)
    cmp.b := rec(b)
    cmp.signaling := f === 20.U && f3 =/= 2.U
    val low = cmp.lt || (cmp.eq && a(w-1))
    val minmax = Mux(isnan(a) && isnan(b),nan(e,s),
      Mux(isnan(b) || (!isnan(a) && (low ^ f3(0))),a,b))
    val sign = MuxLookup(f3,b(w-1))(Seq(1.U -> !b(w-1),2.U -> (a(w-1)^b(w-1))))
    val from = Module(new INToRecFN(64,e,s)).io
    from.in := Mux(rs2(1),io.x,Mux(rs2(0),io.x(31,0),X.word(io.x)))
    from.signedIn := !rs2(0)
    from.roundingMode := rm
    from.detectTininess := 1.U
    val to = Seq(32,64).map { width =>
      val cvt = Module(new RecFNToIN(e,s,width)).io
      cvt.in := rec(a)
      cvt.signedOut := !rs2(0)
      cvt.roundingMode := rm
      cvt
    }
    val exc = Mux(rs2(1),to(1).intExceptionFlags,to(0).intExceptionFlags)
    val convert = if (w == 32) {
      val c = Module(new RecFNToRecFN(11,53,e,s)).io
      c.in := recFNFromFN(11,53,io.a)
      c
    } else {
      val c = Module(new RecFNToRecFN(8,24,e,s)).io
      c.in := recFNFromFN(8,24,single(io.a))
      c
    }
    convert.roundingMode := rm
    convert.detectTininess := 1.U
    when(selected) {
      ready := d.inReady
      divDone := d.outValid_div || d.outValid_sqrt
      if (!pipeline && !externalFma) {
        io.flags := m.exceptionFlags
        io.result := box(canonical(normal(m.out)))
      }
      when(ordinary) {
        when(longOp) {
          io.flags := d.exceptionFlags
          io.result := box(canonical(normal(d.out)))
        }
        switch(f) {
          is(4.U) { io.flags := 0.U; io.result := box(Cat(sign,a(w-2,0))) }
          is(5.U) { io.flags := cmp.exceptionFlags; io.result := box(minmax) }
          is(8.U) { io.flags := convert.exceptionFlags; io.result := box(canonical(normal(convert.out))) }
          is(20.U) {
            io.flags := cmp.exceptionFlags
            io.result := Mux(f3 === 2.U,cmp.eq,Mux(f3 === 1.U,cmp.lt,cmp.lt || cmp.eq))
          }
          is(24.U) {
            io.flags := Cat(exc(2,1).orR,0.U(3.W),exc(0) && !exc(2,1).orR)
            io.result := Mux(rs2(1),to(1).out,X.word(to(0).out))
          }
          is(26.U) { io.flags := from.exceptionFlags; io.result := box(normal(from.out)) }
          is(28.U) {
            io.flags := 0.U
            io.result := Mux(f3(0),classifyRecFN(e,s,rec(a)),X.sx(io.a(w-1,0)))
          }
          is(30.U) { io.flags := 0.U; io.result := box(io.x(w-1,0)) }
        }
      }
    }
  }
  // The assist path also executes translated code and instructions that
  // cannot enter the wide window. There is one non-concurrent fallback FMA.
  if (pipeline) {
    val arithmetic = fused || (ordinary && f <= 2.U)
    val unit = Module(new FmaPipe(1)).io
    val launched = RegInit(false.B)
    unit.valid := io.start && arithmetic && !launched
    unit.inst := i
    unit.a := io.a
    unit.b := io.b
    unit.c := io.c
    unit.frm := io.frm
    unit.cancel := false.B
    unit.tag := 0.U
    when(unit.valid) { launched := true.B }
    when(unit.out.valid) { launched := false.B }
    when(arithmetic) {
      io.done := unit.out.valid
      io.result := unit.out.bits.data
      io.flags := unit.out.bits.flags
    }
  }
}
