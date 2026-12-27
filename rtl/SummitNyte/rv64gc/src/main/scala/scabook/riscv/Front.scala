// Licensed under the Solderpad Hardware License v 2.1
package scabook.riscv

import chisel3._
import chisel3.util._

class WindowLink(w: Int, atlas: Boolean = false, inlet: Boolean = false) extends Bundle {
  val vectors = if(inlet) Some(new VPort(w)) else None
  val pages = if(atlas) Some(Output(new PageViews)) else None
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

class Decoded(val fpTransfers: Boolean = false) extends Bundle {
  val pc = UInt(64.W)
  val raw = UInt(32.W)
  val inst = UInt(32.W)
  val prediction = UInt(64.W)
  def op = inst(6,0)
  def rd = Mux(store || op === 99.U,0.U,inst(11,7))
  def r1 = Mux(X.member(op,23,55,111),0.U,inst(19,15))
  // The address base remains an integer register. f0 is writable.
  def fpLoad = if(fpTransfers) op === 7.U && Fjord.scalar(func) else false.B
  def fpStore = if(fpTransfers) op === 39.U && Fjord.scalar(func) else false.B
  def r2 = Mux(X.member(op,35,51,59,99) || fpStore,inst(24,20),0.U)
  def store = op === 35.U || fpStore
  def load = op === 3.U || fpLoad
  def loadResult = rd.orR || fpLoad
  def control = X.member(op,99,103,111)
  def complex = X.member(op,51,59) && inst(31,25) === 1.U
  def func = inst(14,12)
  def fusion = X.member(op,67,71,75,79)
  def floating = fusion || (op === 83.U && inst(31,27) <= 2.U)
  def root = op === 83.U && inst(31,27) === 11.U && !inst(24,20).orR
  def arithmeticFp(extended: Boolean) = if(extended)
    floating || (op === 83.U && inst(31,27) === 3.U) || root else floating
  def fpLegal(frm: UInt, extended: Boolean = false): Bool = arithmeticFp(extended) && !inst(26) &&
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
      (op === 99.U && !X.member(func,2,3)) || (op === 3.U && func =/= 7.U) ||
      (op === 35.U && !func(2))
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
    val checked = Output(Bool())
    val discard = Output(Bool())
    val learned = Output(Bool())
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
  val entries = p.stages.predictionEntries
  val split = entries > 0
  val address = if (split) Reg(UInt(64.W)) else pc
  val valid = if (split) RegInit(false.B) else active
  val first = if (split) Some(Reg(new Decoded)) else None
  val firstTaken = if (split) Some(Reg(Bool())) else None
  val payload = if (split) Reg(UInt((32*w).W)) else io.fetch.bits
  def permitted(a: UInt): Bool = {
    val fits = if (p.protectedMemory)
      a(27,0) <= ((1 << 28) - 4*w).U else true.B
    a(63,28) === 8.U && !a(0) && fits
  }
  val inRam = permitted(pc)
  val requestInRam = permitted(address)
  val kill = io.start.valid || io.cancel
  val room = if (split) !valid || enq.ready else enq.ready
  val requesting = active && room && (if (split) !kill else !io.cancel)
  io.fetch.address := address
  io.fetch.valid := requesting && requestInRam
  val arrived = requesting && (io.fetch.ready || !requestInRam)
  enq.valid := (if (split) valid && !kill else arrived)
  val half = payload.asTypeOf(Vec(2*w,UInt(16.W)))
  io.checked := false.B
  io.discard := false.B
  io.learned := false.B

  def predict(d: Decoded, base: UInt, bytes: Vec[UInt], start: UInt, n: Int): Bool = {
    val low = bytes(start(n-1,0))
    d.pc := base + (start << 1)
    d.raw := Cat(Mux(low(1,0).andR,bytes(start(n-1,0)+1.U),0.U(16.W)),low)
    d.inst := Compressed(d.raw)
    val k = d.pc(ib,1)
    val follow = d.op === 111.U || (d.op === 99.U && bht(k)(1))
    val hit = d.op === 103.U && mapped(k) && tags(k) === d.pc
    d.prediction := Mux(hit,targets(k),Mux(follow,
      d.pc + Mux(d.op === 111.U,X.immJ(d.inst),X.immB(d.inst)),X.next(d.pc,d.raw)))
    follow || hit
  }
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
    val taken = if (split && j==0) {
      d := first.get
      firstTaken.get
    } else predict(d,pc,half,offset,bits)
    val long = d.raw(1,0).andR
    val fall = X.next(d.pc,d.raw)
    val eligible = inRam && d.pc(63,28) === 8.U && (fall-1.U)(63,28) === 8.U &&
      (d.supported || (p.fastFp.B && io.fs && d.fpLegal(io.frm)))
    // A target near the end can leave only the low half of the
    // instruction. Refetch from that PC instead of wrapping to byte 0.
    val fits = if(p.stages.localPair) (offset +& long) < (2*w).U else true.B
    mask(j) := live && fits && eligible && (j < limit).B
    pause = pause || (live && fits && !eligible && (j < limit).B)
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
  if (split) {
    // Stage A makes a tentative request using only a packet-start PC.
    // Keep the payload, the first prediction and its PC in one elastic slot.
    // No response from the successor lookup can enter rename on its own.
    val incoming = Wire(new Decoded)
    val used = predict(incoming,address,io.fetch.bits.asTypeOf(Vec(2*w,UInt(16.W))),0.U(bits.W),bits)
    val index = log2Ceil(entries)
    val from = Mem(entries,UInt(64.W))
    val to = Mem(entries,UInt(64.W))
    val known = RegInit(0.U(entries.W))
    val id = address(index,1)
    val hit = known(id) && from(id) === address
    val guessed = Mux(hit,to(id),address+(4*w).U)
    val wasHit = RegInit(false.B)
    when(requesting) {
      valid := arrived
      when(arrived) {
        pc := address
        payload := io.fetch.bits
        first.get := incoming
        firstTaken.get := used
        address := guessed
        wasHit := hit
      }
    }
    // Stage B has the actual instruction lengths and the full predicted
    // packet. A bad lookahead can waste a beat, never an architectural
    // operation. Update the advisory table from accepted packets only.
    io.checked := enq.fire && !pause
    io.discard := io.checked && address =/= next
    io.learned := io.checked && wasHit
    when(io.checked) {
      val k = pc(index,1)
      known := known | UIntToOH(k,entries)
      from(k) := pc
      to(k) := next
    }
    when(enq.fire && (pause || io.discard)) {
      address := next
      valid := false.B
      active := !pause
    }
    when(kill) { valid := false.B }
    when(io.start.valid) { address := io.start.bits }
    when(valid) { assert(active && first.get.pc === pc) }
  } else {
    when(enq.fire) {
      pc := next
      active := !pause
    }
    when(io.start.valid) { pc := io.start.bits }
  }
  when(io.cancel) { active := false.B }
  when(io.start.valid) { active := true.B }
}
