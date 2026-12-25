// Licensed under the Solderpad Hardware License v 2.1
package scabook.riscv

import chisel3._
import chisel3.util._

class WindowLink(w: Int) extends Bundle {
  val offer = Output(Bool())
  val interrupt = Output(Bool())
  val f = Output(Vec(32,UInt(64.W)))
  val fs = Output(Bool())
  val frm = Output(UInt(3.W))
  val x = Output(Vec(32,UInt(64.W)))
  val pc = Output(UInt(64.W))
  val mode = Output(UInt(2.W))
  val hold = Input(Bool())
  val commit = Input(Vec(w,new Retirement))
  val resume = Input(UInt(64.W))
}

class FetchBlock(w: Int) extends Bundle {
  val valid = Output(Bool())
  val address = Output(UInt(64.W))
  val bits = Input(UInt((32*w).W))
  val ready = Input(Bool())
}

class Decoded extends Bundle {
  val pc = UInt(64.W)
  val raw = UInt(32.W)
  val inst = UInt(32.W)
  val prediction = UInt(64.W)
  def op = inst(6,0)
  def rd = Mux(store || op === 99.U,0.U,inst(11,7))
  def r1 = Mux(X.member(op,23,55,111),0.U,inst(19,15))
  def r2 = Mux(X.member(op,35,51,59,99),inst(24,20),0.U)
  def store = op === 35.U
  def load = op === 3.U
  def control = X.member(op,99,103,111)
  def complex = X.member(op,51,59) && inst(31,25) === 1.U
  def func = inst(14,12)
  def fusion = X.member(op,67,71,75,79)
  def floating = fusion || (op === 83.U && inst(31,27) <= 2.U)
  def fpLegal(frm: UInt): Bool = floating && !inst(26) &&
    Mux(func === 7.U,frm <= 4.U,func <= 4.U)
  def supported: Bool = {
    val shift = X.member(func,1,5)
    val high = inst(31,25)
    val arithmetic = X.member(op,19,27,51,59) &&
      (!op(3) || shift || func === 0.U || (complex && func(2))) &&
      Mux(op(5), complex || high === 0.U || (high === 32.U && X.member(func,0,5)),
        !shift || ((!op(3) || !inst(25)) &&
          (inst(31,26) === 0.U || (inst(31,26) === 16.U && func === 5.U))))
    arithmetic || X.member(op,23,55,111) || (op === 103.U && func === 0.U) ||
      (op === 99.U && !X.member(func,2,3)) || (load && func =/= 7.U) ||
      (store && !func(2))
  }
}

class Packet(w: Int) extends Bundle {
  val inst = Vec(w,new Decoded)
  val mask = UInt(w.W)
  val pause = Bool()
  val next = UInt(64.W)
}

class Training extends Bundle {
  val pc = UInt(64.W)
  val next = UInt(64.W)
  val taken = Bool()
  val jalr = Bool()
}

// The default scan ends on its first predicted transfer. The paired
// preset may continue from a predicted target still in the returned
// bytes, once, if slot zero supplied the prediction. No second I-port.
class BlockSupply(p: Summit, w: Int) extends Module {
  val io = IO(new Bundle {
    val fs = Input(Bool())
    val frm = Input(UInt(3.W))
    val start = Flipped(Valid(UInt(64.W)))
    val cancel = Input(Bool())
    val fetch = new FetchBlock(w)
    val out = Decoupled(new Packet(w))
    val train = Flipped(Valid(new Training))
    val empty = Output(Bool())
  })
  val h = p.history
  val ib = log2Ceil(h)
  val pc = Reg(UInt(64.W))
  val active = RegInit(false.B)
  val bht = RegInit(VecInit(Seq.fill(h)(1.U(2.W))))
  val tags = Mem(h,UInt(64.W))
  val targets = Mem(h,UInt(64.W))
  val mapped = RegInit(0.U(h.W))
  val t = io.train.bits
  when(io.train.valid) {
    val k = t.pc(ib,1)
    val v = bht(k)
    when(t.jalr) {
      mapped := mapped | UIntToOH(k,h)
      tags(k) := t.pc
      targets(k) := t.next
    }.otherwise {
      bht(k) := Mux(t.taken,Mux(v.andR,v,v+1.U),Mux(v.orR,v-1.U,v))
    }
  }
  val depth = p.blocks
  val fifo = Module(new Queue(new Packet(w),depth,hasFlush=true))
  fifo.io.flush.get := io.cancel || io.start.valid
  io.out <> fifo.io.deq
  io.empty := !fifo.io.deq.valid && !active
  val enq = fifo.io.enq
  io.fetch.address := pc
  // Keep the *entire* returned beat in the certified range. The precise
  // engine can fetch the last halfword or a cross-boundary instruction.
  val fitsRam = if (p.protectedMemory)
    pc(27,0) <= ((1 << 28) - 4*w).U else true.B
  val inRam = pc(63,28) === 8.U && !pc(0) && fitsRam
  io.fetch.valid := active && inRam && enq.ready && !io.cancel
  enq.valid := active && (io.fetch.ready || !inRam) && !io.cancel
  val half = io.fetch.bits.asTypeOf(Vec(2*w,UInt(16.W)))
  val limit = Seq(p.width.fetch,p.width.decode,p.width.rename,p.width.dispatch).min / p.threads
  val mask = Wire(Vec(w,Bool()))
  val bits = log2Ceil(2*w)
  val cursor = if(p.stages.localPair) bits+1 else bits
  var offset: UInt = 0.U(cursor.W)
  var live: Bool = true.B
  var pause: Bool = false.B
  var next: UInt = pc
  for (j <- 0 until w) {
    val d = enq.bits.inst(j)
    val low = half(offset(bits-1,0))
    val long = low(1,0).andR
    d.pc := pc + (offset << 1)
    d.raw := Cat(Mux(long,half(offset(bits-1,0)+1.U),0.U(16.W)),low)
    d.inst := Compressed(d.raw)
    val k = d.pc(ib,1)
    val fall = X.next(d.pc,d.raw)
    val follow = d.op === 111.U || (d.op === 99.U && bht(k)(1))
    val hit = d.op === 103.U && mapped(k) && tags(k) === d.pc
    d.prediction := Mux(hit,targets(k),Mux(follow,
      d.pc + Mux(d.op === 111.U,X.immJ(d.inst),X.immB(d.inst)),fall))
    val eligible = inRam && d.pc(63,28) === 8.U && (fall-1.U)(63,28) === 8.U &&
      (d.supported || (p.fastFp.B && io.fs && d.fpLegal(io.frm)))
    // A target near the end can leave only the low half of the
    // instruction. Refetch from that PC instead of wrapping to byte 0.
    val fits = if(p.stages.localPair) (offset +& long) < (2*w).U else true.B
    mask(j) := live && fits && eligible && (j < limit).B
    pause = pause || (live && fits && !eligible && (j < limit).B)
    val taken = follow || hit
    val step = offset + Mux(long,2.U,1.U)
    val bridge = if(p.stages.localPair && j==0) {
      val relative = d.prediction - pc
      val inside = taken && relative < (4*w).U && !relative(0)
      offset = Mux(inside,relative(bits,1),step)
      inside
    } else {
      offset = step
      false.B
    }
    live = mask(j) && (!taken || bridge)
    next = Mux(mask(j),d.prediction,next)
  }
  enq.bits.next := next
  enq.bits.pause := pause
  enq.bits.mask := mask.asUInt
  when(enq.fire) {
    pc := next
    active := !pause
  }
  when(io.cancel) { active := false.B }
  when(io.start.valid) { pc := io.start.bits; active := true.B }
}
