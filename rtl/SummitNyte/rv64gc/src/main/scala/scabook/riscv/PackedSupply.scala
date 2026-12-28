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
class PackedSupply(p: Summit, w: Int, grove: Option[GrovePlan] = None) extends Module {
  val cfg = p.packing.get
  val scan = cfg.delivery.map(_.scan).getOrElse(w)
  val depth = cfg.delivery.map(_.depth).getOrElse(4*w)
  val ib = log2Ceil(depth)
  val io = IO(new Bundle {
    val horizon = cfg.horizon.map(_ => new HorizonPort)
    val pages = if(cfg.atlas) Some(Input(new PageViews)) else None
    val predictorBus = grove.map(new GroveControl(_,w))
    val hub = cfg.delivery.map(plan => new DeliveryPort(plan,w,grove.get))
    val fetch = new FetchBlock(scan)
    val extra = if (cfg.second) Some(new FetchBlock(scan)) else None
    val fs = Input(Bool())
    val vEnabled = if(cfg.inlet) Some(Input(Bool())) else None
    val roundGroup = if(cfg.rounds>0) Some(Input(Bool())) else None
    val frm = Input(UInt(3.W))
    val start = Flipped(Valid(UInt(64.W)))
    val stack = Input(new Links)
    val cancel = Input(Bool())
    val train = Flipped(Vec(w,Valid(new Training)))
    val take = Input(UInt(log2Ceil(w+1).W))
    val out = Output(Vec(w,new Decoded(cfg.fpTransfers)))
    val available = Output(UInt((ib+1).W))
    val empty = Output(Bool())
    val checked = Output(Bool())
    val discard = Output(Bool())
    val paired = Output(Bool())
  })
  require(isPow2(scan) && p.width.fetch / p.threads >= scan)
  val fifo = Mem(depth,new Decoded)
  val predictor = grove.map(new Grove(_))
  val speculative = grove.map(c => RegInit(0.U(c.width.W)))
  val queue = grove.map(c => Mem(depth,new GrovePath(c)))
  val incomingPath = collection.mutable.ArrayBuffer.empty[GrovePath]
  val head = RegInit(0.U(ib.W))
  val tail = RegInit(0.U(ib.W))
  val count = RegInit(0.U((ib+1).W))
  val pc = Reg(UInt(64.W))
  val active = RegInit(false.B)
  val stack = Reg(new Links)
  val incoming = collection.mutable.ArrayBuffer.empty[(UInt,Decoded,Bool)]
  val turns = collection.mutable.ArrayBuffer.empty[Bool]
  if(cfg.delivery.isEmpty) io.empty := !active && !count.orR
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
  grove.foreach { c =>
    val old = io.predictorBus.get.committed
    val dirs = io.train.map(t => t.valid && !t.bits.jalr)
    val decision = io.predictorBus.get.selection
    val which = decision.map(_.writer).getOrElse(PriorityEncoderOH(VecInit(dirs).asUInt))
    val before = decision.map(_.before).getOrElse(old)
    val writer = Mux1H(which,io.train.map(_.bits))
    val key = index(writer.pc)
    predictor.get.update(which.orR,writer.pc,before,score(counter(key,read(key)))(1),writer.taken)
  }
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
  // Control flow, prediction and all retire PCs stay virtual. A packet
  // cannot straddle two translations. Leave the final bytes to the hart,
  // including a 32-bit instruction that straddles a page.
  def physical(a: UInt) = io.pages.map(v => Mux(v.translated,v.fetch.resolve(a),a)).getOrElse(a)
  def fits(a: UInt) = {
    val inPage = io.pages.map(v => !v.translated || a(11,0) <= (4096-4*scan).U).getOrElse(true.B)
    val pa = physical(a)
    pa(63,28) === 8.U && !a(0) && pa(27,0) <= ((1 << 28)-4*scan).U && inPage
  }
  val running = active && !kill
  val stream = cfg.horizon.map { c =>
    require(scan==16 && cfg.second && cfg.delivery.isDefined)
    val s = Module(new Horizon(c)).io
    s.control <> io.horizon.get
    s.live := running
    s.actual.pc := pc
    s
  }
  val permit = stream.map(s => !s.control.enable || s.offer.valid || s.control.bypass).getOrElse(true.B)
  val wants = running && permit
  io.hub.foreach(_.request := wants && fits(pc))
  val room = wants && io.hub.map(_.credit.orR).getOrElse(count <= (depth-w).U)
  io.fetch.valid := room && fits(pc)
  io.fetch.address := physical(pc)
  val first = io.fetch.valid && io.fetch.ready
  val updates = collection.mutable.ArrayBuffer.empty[UInt]
  // Visible instructions before candidate i in a block cannot have taken
  // a branch. Shift zeros for each earlier conditional, then append the
  // final taken bit only at a block boundary. No direction-to-direction
  // cascade between the lanes of one block.
  var path = speculative.map(x => x: UInt)
  def packet(port: FetchBlock, base: UInt, live: Bool, offset: UInt, initial: Links) = {
    val half = port.bits.asTypeOf(Vec(2*scan,UInt(16.W)))
    val bb = log2Ceil(2*scan)
    var at = 0.U(bb.W)
    var open = live
    var pause = false.B
    var next = base
    var links = initial
    val mask = Wire(Vec(scan,Bool()))
    val conditionals = Wire(Vec(scan,Bool()))
    val changes = Wire(Vec(scan,Bool()))
    val initialHistory = path
    for(i <- 0 until scan) {
      val d = Wire(new Decoded)
      val low = half(at)
      val long = low(1,0).andR
      d.pc := base + (at << 1)
      d.raw := Cat(Mux(long,half(at+1.U),0.U(16.W)),low)
      d.inst := (if(cfg.delivery.nonEmpty) Steering(d.raw) else Compressed(d.raw))
      val j = d.op === 111.U
      val jr = d.op === 103.U
      val cond = d.op === 99.U
      val a = index(d.pc)
      val hist = Mux(predicted(a),tentative(a),read(a))
      val ret = Links.pop(d) && !Links.push(d) && links.valid(0)
      val btb = targets(a)
      val hit = jr && tagged(a) && btb(127,64) === d.pc
      val local = score(counter(a,hist))(1)
      val pick = grove.map { c =>
        val shift = if(i==0) 0.U else PopCount(conditionals.take(i))
        val before = (initialHistory.get << shift)(c.width-1,0)
        val g = predictor.get
        val prediction = new g.Lookup(d.pc,before,local)
        val mode = io.predictorBus.get.mode
        incomingPath += prediction.path
        val choice = Mux(mode === 2.U,prediction.corrected,Mux(mode === 1.U,prediction.guess,local))
        prediction.path.choice := choice
        choice
      }
      val taken = j || (cond && pick.getOrElse(local)) || ret || hit
      val target = Mux(jr,Mux(ret,links.words(0)+X.immI(d.inst),btb(63,0)) & ~1.U(64.W),
        d.pc + Mux(j,X.immJ(d.inst),X.immB(d.inst)))
      d.prediction := Mux(taken,target,X.next(d.pc,d.raw))
      val legal = if(cfg.delivery.nonEmpty) true.B else d.supported || (io.fs && d.fpLegal(io.frm))
      val capacity = io.hub.map(bus => offset.pad(ib)+i.U < bus.credit).getOrElse(true.B)
      mask(i) := open && legal && capacity
      turns += mask(i) && taken
      conditionals(i) := mask(i) && cond
      // The earlier control tracks target changes. With tagged history a
      // taken branch to its own fall-through must still shift in a one.
      val keepOutcome = io.predictorBus.map(_.mode.orR).getOrElse(false.B)
      changes(i) := conditionals(i) && Mux(keepOutcome,taken,d.prediction =/= X.next(d.pc,d.raw))
      val position = offset.pad(ib) + i.U
      incoming += ((position,d,mask(i)))
      if(cfg.delivery.isEmpty) when(mask(i)) {
        fifo(tail + position) := d
        queue.foreach(q => q(tail + position) := incomingPath.last)
      }
      when(mask(i) && cond) { tentative(a) := Cat(hist(8,0),taken) }
      updates += Mux(mask(i) && cond,UIntToOH(a,h),0.U(h.W))
      pause = pause || (open && !legal)
      next = Mux(mask(i),d.prediction,next)
      links = Links.step(links,d,mask(i))
      open = mask(i) && !taken
      at = at + Mux(long,2.U,1.U)
    }
    path = grove.map { c =>
      val shifted = (initialHistory.get << PopCount(conditionals))(c.width-1,0)
      shifted | changes.asUInt.orR
    }
    (PopCount(mask),next,links,pause)
  }
  val (n,following,links,pause) = packet(io.fetch,pc,first,0.U,stack)
  val next = WireDefault(following)
  val after = WireDefault(links)
  val stop = WireDefault(pause || ((if(cfg.delivery.isDefined) wants else room) && !fits(pc)))
  val pushed = WireDefault(n.pad(ib+1))
  io.paired := false.B
  io.checked := false.B
  io.discard := false.B
  io.extra.foreach { port =>
    val successor = Mem(h,UInt(128.W))
    val valid = RegInit(0.U(h.W))
    val key = index(pc)
    val guess = successor(key)
    val late = Mux(valid(key) && guess(127,64) === pc,guess(63,0),pc+(4*scan).U)
    val addr = stream.map(s => Mux(s.control.enable && s.offer.valid,s.offer.bits.second,late)).getOrElse(late)
    port.valid := room && (cfg.delivery.nonEmpty.B || count <= (depth-2*w).U) && fits(addr)
    port.address := physical(addr)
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
  stream.foreach { s =>
    s.actual.second := following
    s.actual.after := next
    s.accept := first
    s.clear := kill || stop
  }
  // Turn64 fall-through. Consume old queued words first. A not-yet-stored
  // suffix can fill the other rename slots, including across a taken edge.
  if(cfg.delivery.isEmpty) {
    io.available := (if(cfg.fallThrough) count+pushed else count)
    for (i <- 0 until w) {
      val old = fifo(head+i.U)
      if (cfg.fallThrough) {
        val choice = incoming.map { case (at,_,valid) => valid && at === i.U-count }.toSeq
        io.out(i) := Mux(i.U < count,old,Mux1H(choice,incoming.map(_._2).toSeq))
        io.predictorBus.foreach(x =>
          x.out(i) := Mux(i.U < count,queue.get(head+i.U),Mux1H(choice,incomingPath.toSeq)))
      } else {
        io.out(i) := old
        io.predictorBus.foreach(x => x.out(i) := queue.get(head+i.U))
      }
    }
    head := head+io.take
    tail := tail+pushed
    count := count+pushed-io.take
  } else {
    val x = io.hub.get
    val blocked = RegInit(false.B)
    val decoded = x.decoded
    x.amount := pushed
    x.consume := io.take
    x.flush := kill
    x.fs := io.fs
    x.frm := io.frm
    x.transfers := PopCount(turns.toSeq)
    for(i <- 0 until scan) {
      val choice = incoming.map { case (at,_,ok) => ok && at === i.U }.toSeq
      val row = x.in(i)
      row.raw := Mux1H(choice,incoming.map(_._2.raw).toSeq)
      row.pc := Mux1H(choice,incoming.map(_._2.pc).toSeq)
      row.target := Mux1H(choice,incoming.map(_._2.prediction).toSeq)
      row.path := Mux1H(choice,incomingPath.toSeq)
      assert(PopCount(choice) === (i.U < pushed).asUInt)
    }
    def supported(d: DecodedHead) = io.vEnabled.map(enable =>
      d.allowed && (enable || !Inlet.arithmetic(d.op.inst)) &&
      io.roundGroup.map(ok => !Cove.encoded(d.op.inst) || (enable && ok)).getOrElse(true.B)
    ).getOrElse(d.allowed)
    var prefix = true.B
    val allowed = Wire(Vec(w,Bool()))
    for(i <- 0 until w) {
      val d = decoded(i)
      allowed(i) := prefix && i.U < x.grants && supported(d)
      prefix = allowed(i)
      io.out(i) := d.op
      io.predictorBus.get.out(i) := d.path
    }
    io.available := PopCount(allowed)
    // An unsupported head suspends speculative decode until the previous
    // prefix leaves. The precise controller re-fetches at its own PC.
    // A concurrent older redirect cancels this condition as well.
    when(x.grants.orR && !supported(decoded(0))) { blocked := true.B }
    when(kill) { blocked := false.B }
    io.empty := blocked || (!active && !x.buffered.orR)
  }
  predicted := predicted | union(updates.toSeq)
  when(first) {
    pc := next
    stack := after
    speculative.foreach(_ := path.get)
  }
  when(stop) { active := false.B }
  when(kill) {
    head := 0.U; tail := 0.U; count := 0.U
    predicted := 0.U
    active := io.start.valid && !io.cancel
    pc := io.start.bits
    stack := io.stack
    speculative.foreach(_ := io.predictorBus.get.restart)
  }
}
