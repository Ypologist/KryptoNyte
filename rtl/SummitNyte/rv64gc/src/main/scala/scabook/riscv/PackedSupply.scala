// Licensed under the Solderpad Hardware License v 2.1
package scabook.riscv

import chisel3._
import chisel3.util._

// Speculative stack copies travel with the rename checkpoint. Use the
// original length for C.JALR/C.JR, including x1/x5 coroutine exchanges.
class Links extends Bundle {
  val valid = UInt(8.W)
  val words = Vec(8,UInt(64.W))
}
object Links {
  def link(r: UInt): Bool = X.member(r,1,5)
  def pop(d: Decoded): Bool = d.op === 103.U && link(d.r1) && d.r1 =/= d.rd
  def push(d: Decoded): Bool = X.member(d.op,103,111) && link(d.rd)
  def step(s: Links, d: Decoded, accept: Bool): Links = {
    val n = WireDefault(s)
    when(accept && push(d)) {
      n.words(0) := X.next(d.pc,d.raw)
      when(!pop(d) || !s.valid(0)) {
        n.valid := Cat(s.valid(6,0),true.B)
        for (i <- 1 until 8) n.words(i) := s.words(i-1)
      }
    }.elsewhen(accept && pop(d)) {
      n.valid := s.valid >> 1
      for (i <- 0 until 7) n.words(i) := s.words(i+1)
    }
    n
  }
}

// Two parallel instruction blocks, one variable-length decode stream.
// A stale successor can waste the extra read, never inject an instruction.
// Unlike a row FIFO an accepted transfer leaves no hole at rename.
class PackedSupply(p: Summit, w: Int) extends Module {
  val cfg = p.packing.get
  val depth = 4*w
  val ib = log2Ceil(depth)
  val io = IO(new Bundle {
    val fetch = new FetchBlock(w)
    val extra = if (cfg.second) Some(new FetchBlock(w)) else None
    val fs = Input(Bool())
    val frm = Input(UInt(3.W))
    val start = Flipped(Valid(UInt(64.W)))
    val stack = Input(new Links)
    val cancel = Input(Bool())
    val train = Flipped(Vec(w,Valid(new Training)))
    val take = Input(UInt(log2Ceil(w+1).W))
    val out = Output(Vec(w,new Decoded))
    val available = Output(UInt((ib+1).W))
    val empty = Output(Bool())
    val checked = Output(Bool())
    val discard = Output(Bool())
    val paired = Output(Bool())
  })
  require(isPow2(w) && p.width.fetch / p.threads >= w)
  val fifo = Mem(depth,new Decoded)
  val head = RegInit(0.U(ib.W))
  val tail = RegInit(0.U(ib.W))
  val count = RegInit(0.U((ib+1).W))
  val pc = Reg(UInt(64.W))
  val active = RegInit(false.B)
  val stack = Reg(new Links)
  val incoming = collection.mutable.ArrayBuffer.empty[(UInt,Decoded,Bool)]
  io.empty := !active && !count.orR
  assert(io.take <= io.available && count <= depth.U)
  val kill = io.cancel || io.start.valid
  val h = p.history
  val b = log2Ceil(h)
  require(b == 9)
  def index(a: UInt): UInt = a(b,1) ^ a(2*b,b+1)
  def counter(row: UInt, hist: UInt): UInt = Cat(row ^ hist(8,0) ^ hist(9,3),hist(1,0))
  val history = Mem(h,UInt(10.W))
  val tentative = Mem(h,UInt(10.W))
  val predicted = RegInit(0.U(h.W))
  val learned = RegInit(0.U(h.W))
  val table = Mem(4*h,UInt(2.W))
  val trained = RegInit(0.U((4*h).W))
  def read(a: UInt) = Mux(learned(a),history(a),0.U(10.W))
  def score(k: UInt) = Mux(trained(k),table(k),Mux(k(0),2.U,1.U))
  val targets = Mem(h,UInt(128.W))
  val tagged = RegInit(0.U(h.W))
  def union(s: Seq[UInt]) = s.reduce(_ | _)
  val writes = io.train.map { t =>
    val a = index(t.bits.pc)
    val old = read(a)
    val k = counter(a,old)
    val v = score(k)
    val dir = t.valid && !t.bits.jalr
    val indirect = t.valid && t.bits.jalr
    when(dir) {
      history(a) := Cat(old(8,0),t.bits.taken)
      table(k) := Mux(t.bits.taken,Mux(v.andR,v,v+1.U),Mux(v.orR,v-1.U,v))
    }
    when(indirect) { targets(a) := Cat(t.bits.pc,t.bits.next) }
    (Mux(dir,UIntToOH(a,h),0.U),Mux(dir,UIntToOH(k,4*h),0.U),Mux(indirect,UIntToOH(a,h),0.U))
  }
  // Same-index predictor updates are hints. Prefer the youngest on a tie.
  learned := learned | union(writes.map(_._1))
  trained := trained | union(writes.map(_._2))
  tagged := tagged | union(writes.map(_._3))
  def fits(a: UInt) = a(63,28) === 8.U && !a(0) && a(27,0) <= ((1 << 28) - 4*w).U
  val room = active && !kill && count <= (depth-w).U
  io.fetch.valid := room && fits(pc)
  io.fetch.address := pc
  val first = io.fetch.valid && io.fetch.ready
  val updates = collection.mutable.ArrayBuffer.empty[UInt]
  def packet(port: FetchBlock, base: UInt, live: Bool, offset: UInt, initial: Links) = {
    val half = port.bits.asTypeOf(Vec(2*w,UInt(16.W)))
    val bb = log2Ceil(2*w)
    var at = 0.U(bb.W)
    var open = live
    var pause = false.B
    var next = base
    var links = initial
    val mask = Wire(Vec(w,Bool()))
    for(i <- 0 until w) {
      val d = Wire(new Decoded)
      val low = half(at)
      val long = low(1,0).andR
      d.pc := base + (at << 1)
      d.raw := Cat(Mux(long,half(at+1.U),0.U(16.W)),low)
      d.inst := Compressed(d.raw)
      val j = d.op === 111.U
      val jr = d.op === 103.U
      val cond = d.op === 99.U
      val a = index(d.pc)
      val hist = Mux(predicted(a),tentative(a),read(a))
      val ret = Links.pop(d) && !Links.push(d) && links.valid(0)
      val btb = targets(a)
      val hit = jr && tagged(a) && btb(127,64) === d.pc
      val taken = j || (cond && score(counter(a,hist))(1)) || ret || hit
      val target = Mux(jr,Mux(ret,links.words(0)+X.immI(d.inst),btb(63,0)) & ~1.U(64.W),
        d.pc + Mux(j,X.immJ(d.inst),X.immB(d.inst)))
      d.prediction := Mux(taken,target,X.next(d.pc,d.raw))
      val legal = d.supported || (io.fs && d.fpLegal(io.frm))
      mask(i) := open && legal
      val position = offset.pad(ib) + i.U
      incoming += ((position,d,mask(i)))
      when(mask(i)) { fifo(tail + position) := d }
      when(mask(i) && cond) { tentative(a) := Cat(hist(8,0),taken) }
      updates += Mux(mask(i) && cond,UIntToOH(a,h),0.U(h.W))
      pause = pause || (open && !legal)
      next = Mux(mask(i),d.prediction,next)
      links = Links.step(links,d,mask(i))
      open = mask(i) && !taken
      at = at + Mux(long,2.U,1.U)
    }
    (PopCount(mask),next,links,pause)
  }
  val (n,following,links,pause) = packet(io.fetch,pc,first,0.U,stack)
  val next = WireDefault(following)
  val after = WireDefault(links)
  val stop = WireDefault(pause || (room && !fits(pc)))
  val pushed = WireDefault(n.pad(ib+1))
  io.paired := false.B
  io.checked := false.B
  io.discard := false.B
  io.extra.foreach { port =>
    val successor = Mem(h,UInt(128.W))
    val valid = RegInit(0.U(h.W))
    val key = index(pc)
    val guess = successor(key)
    val addr = Mux(valid(key) && guess(127,64) === pc,guess(63,0),pc+(4*w).U)
    port.valid := room && count <= (depth-2*w).U && fits(addr)
    port.address := addr
    val check = first && !pause && port.valid && port.ready
    when(first && !pause) {
      successor(key) := Cat(pc,following)
      valid := valid | UIntToOH(key,h)
    }
    val (m,next2,stack2,pause2) = packet(port,addr,check && following === addr,n,links)
    io.checked := check
    io.discard := check && following =/= addr
    io.paired := m.orR
    when(m.orR) { next := next2; after := stack2 }
    when(pause2) { stop := true.B }
    pushed := n +& m
  }
  // Turn64 fall-through. Consume old queued words first. A not-yet-stored
  // suffix can fill the other rename slots, including across a taken edge.
  io.available := (if(cfg.fallThrough) count+pushed else count)
  for (i <- 0 until w) {
    val old = fifo(head+i.U)
    if (cfg.fallThrough) {
      val choice = incoming.map { case (at,_,valid) => valid && at === i.U-count }.toSeq
      io.out(i) := Mux(i.U < count,old,Mux1H(choice,incoming.map(_._2).toSeq))
    } else io.out(i) := old
  }
  head := head+io.take
  tail := tail+pushed
  count := count+pushed-io.take
  predicted := predicted | union(updates.toSeq)
  when(first) { pc := next; stack := after }
  when(stop) { active := false.B }
  when(kill) {
    head := 0.U; tail := 0.U; count := 0.U
    predicted := 0.U
    active := io.start.valid && !io.cancel
    pc := io.start.bits
    stack := io.stack
  }
}
