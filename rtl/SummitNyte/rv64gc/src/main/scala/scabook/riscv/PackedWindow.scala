// Licensed under the Solderpad Hardware License v 2.1
package scabook.riscv

import chisel3._
import chisel3.util._

class Names(t: Int, q: Int) extends Bundle {
  val a = UInt(t.W)
  val b = UInt(t.W)
  val c = UInt(t.W)
  val dst = UInt(t.W)
  val old = UInt(t.W)
  val ticket = UInt(q.W)
}
class StoreWord extends Bundle {
  val address = UInt(64.W)
  val data = UInt(64.W)
  val size = UInt(2.W)
}

// A ticket covers exactly the older unretired stores. Unknown older addresses
// normally block a load. A subword can use a wider store. For a partially covered load
// wait for the overlap to drain instead of guessing the missing bytes.
class StoreFile(depth: Int, base: UInt) {
  val bits = log2Ceil(depth)
  val cells = Reg(Vec(depth,new StoreWord))
  val address = RegInit(0.U(depth.W))
  val data = RegInit(0.U(depth.W))
  def low(ticket: UInt) = ticket(bits-1,0)
  def bytes(size: UInt) = VecInit(1.U,3.U,15.U,255.U)(size)
  def mask(a: UInt, size: UInt) = (bytes(size) << a(2,0))(7,0)
  def check(ticket: UInt, addr: UInt, size: UInt): (Bool,Bool,UInt,Bool,Bool) = {
    val count = ticket - base
    val need = mask(addr,size)
    val compare = cells.zipWithIndex.map { case (s,i) =>
      val older = (i.U(bits.W)-low(base)) < count
      val clash = s.address(63,3) === addr(63,3) && (mask(s.address,s.size) & need).orR
      (older && !address(i),older && address(i) && clash)
    }
    val unknown = compare.map(_._1).reduce(_ || _)
    val matchSet = VecInit(compare.map(_._2)).asUInt
    val wrapped = matchSet & (UIntToOH(low(base),depth)-1.U)
    val latest = Mux(wrapped.orR,wrapped,matchSet)
    val k = ~PriorityEncoder(Reverse(latest))
    val s = cells(k)
    val covered = (mask(s.address,s.size) & need) === need
    val forward = matchSet.orR && covered && data(k)
    val shifted = s.data >> Cat(addr(2,0)-s.address(2,0),0.U(3.W))
    // Keep unknown distinct from a known partial or incomplete alias.
    (!unknown && (!matchSet.orR || forward),forward,shifted,unknown,unknown && !matchSet.orR)
  }
}

// Span/Knot-style per-instruction allocation and recovery. Decode and
// retirement may cross any number of predicted fall-through boundaries.
// The precise hart is the sole owner of architecturally visible state.
class PackedWindow(p: Summit, measured: Boolean = false, pooled: Boolean = false,
                   relay: Option[RelayPlan] = None, fold: Boolean = false,
                   grove: Option[GrovePlan] = None) extends Module {
  val direction = grove.map(_ => IO(Input(UInt(2.W))))
  val preferError = grove.filter(_.cairn).map(_ => IO(Input(Bool())))
  val trainingSlot = grove.filter(_.cairn).map(_ => IO(Output(UInt(p.width.dispatch.W))))
  val observed = grove.map(_ => IO(Output(new GroveCount(p.width.dispatch))))
  require(!fold || pooled)
  val erase = if(fold) Some(IO(Input(UInt(2.W)))) else None
  val removed = if(fold) Some(IO(Output(new FoldStats))) else None
  require(relay.isEmpty || pooled)
  val policy = relay.map(_ => IO(Input(UInt(2.W))))
  val events = relay.map(_ => IO(Output(new RelayEvents)))
  val shared = if(pooled) Some(IO(new ContextPort(p))) else None
  val io = IO(new WindowIO(p,measured))
  val cfg = p.packing.get
  val anticipate = if(cfg.brook) Some(IO(Input(UInt(2.W)))) else None
  val hint = if(cfg.brook) Some(IO(Output(new BrookHint))) else None
  require(!cfg.weave || (pooled && cfg.delivery.isDefined))
  val combine = if(cfg.weave) Some(IO(Input(Bool()))) else None
  val compound = if(cfg.weave) Some(IO(Output(new WeaveCount(p.width.dispatch)))) else None
  val ways = p.threads
  val w = p.width.dispatch / ways
  val n = p.perHart
  val slots = 0 until n
  val lanes = 0 until w
  val mapped = if(cfg.inlet) 96 else 64
  val fpTimes = if(cfg.inlet) Cove.times(cfg) else Shoal.times
  val regs = p.prf / ways
  val rb = log2Ceil(n)
  val tb = log2Ceil(regs)
  val depth = cfg.stores
  val qb = log2Ceil(depth)+1
  val maxLoads = p.lsq / ways - depth
  val limit = Seq(p.width.decode,p.width.rename,p.width.dispatch).min / ways
  val iw = p.width.issue / ways
  val cw = p.width.retire / ways
  val dividers = p.pipes.complex / ways
  val mul = cfg.products / ways
  require(dividers > 0 && mul >= dividers)
  val nfp = p.pipes.floating / ways
  val nb = p.pipes.branch / ways
  val nl = p.pipes.loads / ways
  val ns = p.pipes.stores.min(p.pipes.addresses) / ways
  require((w==4 || w==8 || (w==10 && cfg.delivery.isDefined)) && n>=2*w && regs==n+mapped && p.fastFp && p.protectedMemory)
  require(Seq(limit,iw,cw,nl,mul,nb,ns,nfp).forall(i => i>0 && i<=w))
  require((iw <= (p.pipes.simple+p.pipes.complex)/ways || cfg.delivery.isDefined) && maxLoads>=w && depth>=w)
  require(p.iq / ways >= n && p.checkpoints / ways >= n)
  val h = io.h
  val active = RegInit(false.B)
  val precise = RegInit(false.B)
  private val single = h.vectors.map(_.single.valid).getOrElse(false.B)
  val start = h.offer && !active && (!precise || single) && io.enable
  val abort = active && (h.interrupt || !io.enable)
  val run = active && !abort
  val front = Module(new PackedSupply(p,w,grove)).io
  val horizon = cfg.horizon.map(_ => IO(new HorizonPort))
  horizon.foreach(_ <> front.horizon.get)
  val transport = cfg.delivery.map(plan => IO(new DeliveryPort(plan,w,grove.get)))
  transport.foreach(_ <> front.hub.get)
  front.pages.foreach(_ := h.pages.get)
  front.fs := h.fs
  front.vEnabled.foreach(_ := h.vectors.get.enabled || single)
  front.roundGroup.foreach(_ := Cove.group(h.vectors.get.config))
  front.frm := h.frm
  io.fetch <> front.fetch
  io.extra.foreach(_ <> front.extra.get)

  def bits(s: Seq[Bool]) = VecInit(s).asUInt
  def union(s: Seq[UInt]) = s.reduce(_ | _)
  def any(s: Seq[Bool]) = s.foldLeft(false.B)(_ || _)
  def count(s: Seq[Bool]): UInt = if(s.isEmpty) 0.U else PopCount(s)
  def one(v: Bool, idx: UInt, size: Int = n) = Mux(v,UIntToOH(idx,size),0.U(size.W))
  def plus(a: UInt,b: UInt) = Ring.add(a,b,n)
  require(!cfg.shoal || pooled)
  def isFp(d: Decoded) = d.arithmeticFp(cfg.shoal)
  def round(d: Decoded) = (cfg.rounds>0).B && Cove.encoded(d.inst)
  def isV(d: Decoded) = if(cfg.inlet) Inlet.arithmetic(d.inst) || round(d) else false.B
  def fpWriter(d: Decoded) = isFp(d) || d.fpLoad
  def name(d: Decoded) = if(cfg.inlet) Cat(isV(d),fpWriter(d),d.rd) else Cat(isFp(d),d.rd)
  def fpClass(d: Decoded) = if(cfg.rounds>0)
    Mux(round(d),512.U(10.W),Delta.classes(d,h.vectors.get.config))
    else if(cfg.binary16) Delta.classes(d,h.vectors.get.config)
    else if(cfg.inlet) Inlet.classes(d,h.vectors.get.config.wide) else Shoal.classes(d)
  def group(x: UInt) = if(cfg.inlet) x.pad(7) else x
  val head = RegInit(0.U(rb.W))
  val tail = RegInit(0.U(rb.W))
  val used = RegInit(0.U(log2Ceil(n+1).W))
  val pending = RegInit(0.U(n.W))
  val done = RegInit(0.U(n.W))
  val waiting = RegInit(0.U(n.W)) // M/F grants awaiting writeback
  val names = Reg(Vec(n,new Names(tb,qb)))
  val inst = Mem(n,new Decoded(cfg.fpTransfers))
  val snapshots = grove.map(c => Mem(n,new GrovePath(c)))
  val resolved = grove.map(_ => Mem(n,Bool()))
  val next = Mem(n,UInt(64.W))
  val flags = Mem(n,UInt(5.W))
  val bad = RegInit(0.U(n.W))
  val classes = Reg(Vec(n,UInt((if(cfg.shoal) 6+fpTimes.size else 6).W)))
  val maps = Mem(n,Vec(mapped,UInt(tb.W)))
  val stacks = Mem(n,new Links)
  val committed = RegInit(0.U.asTypeOf(new Links))
  val dispatched = Reg(new Links)
  val free = Reg(Vec(n,UInt(tb.W)))
  val rat = Reg(Vec(mapped,UInt(tb.W)))
  val value = Mem(regs,UInt(64.W))
  val upper = if(cfg.inlet) Some(Mem(regs,UInt(64.W))) else None
  val written = RegInit(0.U(regs.W))
  val ready = RegInit(0.U(regs.W))
  val first64 = ((BigInt(1)<<mapped)-1).U(regs.W)
  val sqBase = RegInit(0.U(qb.W))
  val sqTail = RegInit(0.U(qb.W))
  val sq = new StoreFile(depth,sqBase)
  require(!cfg.disambiguate || pooled)
  val passUnknown = if(cfg.disambiguate) Some(IO(Input(Bool()))) else None
  val disambiguation = if(cfg.disambiguate) Some(IO(Output(new TideCount))) else None
  val tide = if(cfg.disambiguate) Some(new Tide(n,w)) else None
  val pairs = if(cfg.weave) Some(new PairState(n,w)) else None
  val prediction = relay.map(c => new Relay(c,n,depth,tb,w))
  val ahead = Wire(Bool())
  val cut = Wire(UInt(rb.W))
  val target = Wire(UInt(64.W))
  val stop = Wire(Bool())
  val resetWindow = start || stop
  val flush = resetWindow || ahead
  val busy = used.orR
  private val recent = shared.flatMap(_.preview).map(_.map { r =>
    (one(r.valid,names(r.bits.tag).dst,regs),r.bits.value,r.bits.high)
  })
  private val incoming = recent.map(xs => union(xs.map(_._1)))
  val awakeNow = incoming.map(ready | _).getOrElse(ready)
  def operand(a: UInt) = {
    val scalar = Mux(a(5),h.f(a(4,0)),h.x(a(4,0)))
    val fallback = h.vectors.map(v => Mux(a(6),v.regs(a(4,0))(63,0),scalar)).getOrElse(scalar)
    val saved = Mux(written(a),value(a),fallback)
    recent.map(xs => Mux(incoming.get(a),Mux1H(xs.map(z => z._1(a) -> z._2)),saved)).getOrElse(saved)
  }
  def high(a: UInt): UInt = {
    val saved = Mux(written(a),upper.get(a),h.vectors.get.regs(a(4,0))(127,64))
    Mux(incoming.get(a),Mux1H(recent.get.map(z => z._1(a) -> z._3.get)),saved)
  }
  def distance(i: UInt) = Ring.distance(head,i,n)
  def older(a: UInt,b: UInt) = (a < head) === (b < head) && a < b || (a >= head && b < head)
  val afterHead = ~((UIntToOH(head,n))-1.U)
  def oldest(mask: UInt): UInt = {
    val high = mask & afterHead
    PriorityEncoderOH(Mux(high.orR,high,mask))
  }
  // The host may place a device register inside the RAM aperture.
  // Serialize every access to that doubleword on the precise path.
  def legal(a: UInt, size: UInt) = a(63,28) === 8.U && a(63,3) =/= io.deviceWord.get &&
    !(a(2,0) & VecInit(0.U,1.U,3.U,7.U)(size)).orR
  def extend(raw: UInt, f: UInt): UInt = MuxLookup(f,raw)(Seq(
    0.U -> X.sx(raw(7,0)), 1.U -> X.sx(raw(15,0)), 2.U -> X.word(raw),
    4.U -> raw(7,0), 5.U -> raw(15,0), 6.U -> raw(31,0)))
  // The speculative result, a retiring reread, and any tentative value
  // from the older store's physical name must agree on the result format.
  def loaded(raw: UInt,d: Decoded): UInt =
    if(cfg.fpTransfers) Mux(d.fpLoad,Fjord.box(raw,d.func),extend(raw,d.func)) else extend(raw,d.func)
  val live = bits(slots.map(i => distance(i.U(rb.W)) < used))
  val load = bits(classes.map(_(0)))
  val store = bits(classes.map(_(1)))
  val branch = bits(classes.map(_(2)))
  val complex = bits(classes.map(_(3)))
  val fp = bits(classes.map(_(4)))
  val divide = bits(classes.map(_(5)))
  val m = if(pooled) Seq.empty else Seq.fill(dividers)(Module(new ComplexPipe(rb)).io)
  val extraM = if(pooled) Seq.empty else Seq.fill(mul-dividers)(Module(new ProductLane(rb)).io)
  val f = if(pooled) Seq.empty else Seq.fill(nfp)(Module(new FmaPipe(rb)).io)

  // Retire a contiguous prefix. A faulting access, including a failed
  // speculative read, returns to the precise decoder at its original PC.
  val at = lanes.map(j => plus(head,j.U))
  val d = at.map(inst(_))
  val before = at.map(names(_))
  val pop = Wire(Vec(w,Bool()))
  val replay = Wire(Vec(w,Bool()))
  val bind = Wire(Vec(w,Bool()))
  val wb = before.map(r => sq.cells(sq.low(r.ticket)))
  val popStores = lanes.map(j => pop(j) && d(j).store)
  val popLoads = lanes.map(j => pop(j) && d(j).load)
  def bank(addr: UInt) = addr(log2Ceil(p.l1d.banks)+2,3)
  val ordered = shared.map(_.recheck).getOrElse(cfg.shared.B)
  val savedAddress = Mem(n,UInt(64.W))
  // The sibling's writes arrive one edge after commitment. Include newly
  // completed loads in the comparison. The bit stays set until squash or
  // retirement, even if the peer later restores the same value.
  val poisoned = if(pooled) Some(RegInit(0.U(n.W))) else None
  val stale = shared.map { ctx =>
    val matchWord = bits(slots.map { i =>
      any(ctx.snoop.map(s => s.valid && s.bits === savedAddress(i.U)(63,3)))
    })
    (poisoned.get | matchWord) & done & load & live
  }.getOrElse(0.U(n.W))
  // Only pooled contexts need the prefix before arbitration. Measurement
  // alone must leave the unshared control and selection logic intact.
  val eligible = if(!pooled) Seq.empty else lanes.map(j => run && j.U < used && (j < cw).B &&
    (0 to j).map(i => done(at(i)) && !bad(at(i))).reduce(_ && _))
  shared.foreach { ctx =>
    ctx.wantPop := count(eligible)
    ctx.hasStore := any(lanes.map(j => eligible(j) && d(j).store))
  }
  def popCredit(j: Int) = shared.map(c => j.U < c.pop).getOrElse(true.B)
  def reread(k: UInt): Bool = tide.map(x => ordered || x.owed(k)).getOrElse(ordered)
  val binding = lanes.map(j => d(j).store || (reread(at(j)) && d(j).load))
  val addresses = lanes.map(j => Mux(d(j).store,wb(j).address,savedAddress(at(j))))
  var latest = prediction.map(_.prior)
  var prefix = run
  var resume = h.pc
  var stack = committed
  for(j <- lanes) {
    val b = d(j)
    val k = at(j)
    val port = io.data(j)
    val doneHere = j.U < used && done(k) && (j < cw).B
    val isStore = b.store
    // Retiring loads see the state before concurrent peer stores. When
    // both harts could publish stores, prohibit a store->load inversion
    // on either side. With a single writer, put the reader first.
    val afterWrite = shared.map(c => c.peerStore && b.load && any(popStores.take(j))).getOrElse(false.B)
    val ok = if(pooled) prefix && doneHere && popCredit(j) && !afterWrite else prefix && doneHere
    val safe = !bad(k)
    val conflict = any((0 until j).map(i => bind(i) &&
      (bank(addresses(i)) === bank(addresses(j)) || (d(i).store && b.load))))
    val room = !conflict && Mux(isStore,count(popStores.take(j)) < ns.U,count(popLoads.take(j)) < nl.U)
    bind(j) := ok && binding(j) && safe && room
    val access = bind(j) && port.ready
    val failed = !safe || (access && port.error)
    val raw = value(before(j).dst)
    val mismatch = if(pooled) b.load && Mux(ordered,access && loaded(port.read,b) =/= raw,stale(k))
      else ordered && b.load && access && loaded(port.read,b) =/= raw
    val rejectedGuess = prediction.map { p =>
      p.witness(j) := latest.get
      p.verify(j,k,b,savedAddress(k),raw)
    }
    // An older store cannot bind on the edge of this read. The global
    // ordered control also rechecks every load. Preserve peer snoops.
    val readChanged = tide.map { x =>
      x.mismatch(j) := b.load && x.owed(k) && access && !failed && loaded(port.read,b) =/= raw
      when(pop(j) && b.load && x.owed(k)) {
        assert(access && !x.mismatch(j) && !any(popStores.take(j)))
      }
      x.mismatch(j)
    }.getOrElse(false.B)
    val retry = rejectedGuess.map(r => mismatch || r).getOrElse(mismatch) || readChanged
    pop(j) := ok && !failed && !retry && (!binding(j) || access)
    replay(j) := ok && (failed || retry)
    latest = latest.map { prior =>
      val updated = WireDefault(prior)
      when(popStores(j)) {
        updated.valid := true.B
        updated.bits.pc := b.pc
        updated.bits.address := wb(j).address
        updated.bits.size := wb(j).size
      }
      updated
    }
    prefix = pop(j)
    val c = h.commit(j)
    c.valid := pop(j)
    c.rd := Mux(isV(b),0.U,b.rd)
    h.vectors.foreach(_.data(j) := Cat(upper.get(before(j).dst),raw))
    c.fp := fpWriter(b)
    c.pc := b.pc
    c.insn := b.raw
    c.mode := h.mode
    c.data := Mux(name(b).orR && !isV(b),raw,0.U)
    c.flags := Mux(isFp(b) || isV(b),flags(k),0.U)
    val pc = next(k)
    val train = front.train(j)
    train.valid := pop(j) && b.control && b.op =/= 111.U
    train.bits.pc := b.pc
    train.bits.next := pc
    val changed = pc =/= X.next(b.pc,b.raw)
    train.bits.taken := resolved.map(t =>
      Mux(direction.get.orR && b.op === 99.U,t(k),changed)).getOrElse(changed)
    train.bits.jalr := b.op === 103.U
    when(pop(j)) {
      assert(b.pc === resume)
      free(k) := before(j).old
    }
    resume = Mux(pop(j),pc,resume)
    stack = Links.step(stack,b,pop(j))
  }
  committed := stack
  shared.foreach { ctx =>
    ctx.rejected := any(lanes.map(j => replay(j) && d(j).load && !bad(at(j)) && !io.data(j).error))
    ctx.examined := bits(popLoads)
  }
  val consumed = PopCount(pop)
  h.resume := resume
  h.hold := active || start
  stop := abort || replay.asUInt.orR || (run && Mux(single,pop(0),front.empty && !busy))
  when(stop && !abort) { precise := true.B }
  when(!io.enable || !h.offer || h.interrupt) { precise := false.B }
  when(start) { active := true.B }
  when(stop) { active := false.B }

  // One pool, oldest eligible first. Stores can present address and data
  // separately. M and FP pipes are assigned by grant rank, not ROB index.
  val aReady = bits(names.map(x => awakeNow(x.a)))
  val bReady = bits(names.map(x => awakeNow(x.b)))
  val advanceAcc = if(cfg.lateAcc) Some(IO(Input(Bool()))) else None
  val fastAcc = advanceAcc.map(_ => IO(Output(UInt(w.W))))
  val opportunity = advanceAcc.map { enable =>
    // Only a guaranteed fixed-latency MUL or FMA writer can promise a
    // late addend. Reset both age stages on any context kill. A stale
    // ROB slot must never wake a new owner of the physical register.
    val issued = Wire(UInt(regs.W))
    val prior = RegInit(0.U(regs.W))
    val promised = RegInit(0.U(regs.W))
    prior := Mux(flush,0.U,issued)
    promised := Mux(flush,0.U,prior)
    val eligible = bits(slots.map(i => enable && classes(i)(8) && promised(names(i).c)))
    (issued,eligible)
  }
  val cReady = bits(names.map(x => awakeNow(x.c))) | opportunity.map(_._2).getOrElse(0.U)
  val hasA = bits(names.map(x => sq.address(sq.low(x.ticket))))
  val hasB = bits(names.map(x => sq.data(sq.low(x.ticket))))
  val normal = aReady & bReady & cReady & ~store
  val pieces = store & ((aReady & ~hasA) | (bReady & ~hasB))
  // A suffix remains pending until its prefix produces both results.
  // Exclude it from *both* ordinary and same-cycle chained grants.
  val schedulable = pairs.map(x => pending & ~x.tail).getOrElse(pending)
  val candidates = schedulable & (normal | pieces)
  val freeDiv = if(pooled) 0.U(dividers.W) else bits(m.map(x => !x.dividing))
  val divCount = PopCount(freeDiv)
  val selected = Wire(Vec(w,UInt(n.W)))
  val linked = Wire(Vec(w,Bool()))
  val issue = Wire(Vec(w,Bool()))
  val idx = selected.map(OHToUInt(_))
  val req = idx.map(inst(_))
  val src = idx.map(names(_))
  val mulOps = lanes.map(j => (selected(j) & complex).orR)
  val divOps = lanes.map(j => (selected(j) & divide).orR)
  val fpOps = lanes.map(j => (selected(j) & fp).orR)
  val brOps = lanes.map(j => (selected(j) & branch).orR)
  val ldOps = lanes.map(j => (selected(j) & load).orR)
  val stOps = lanes.map(j => (selected(j) & store).orR)
  val half = iw/2
  val bypass = Wire(UInt(n.W))
  val sources = (0 until half).map(j => selected(j).orR &&
    !(mulOps(j) || fpOps(j) || ldOps(j) || stOps(j)) && name(req(j)).orR)
  def linkedTo(t: UInt): Bool = any((0 until half).map(j => sources(j) && t === src(j).dst))
  if(cfg.chain) {
    bypass := schedulable & ~(store | complex | fp | normal) & bits(slots.map { r =>
      (aReady(r) || linkedTo(names(r).a)) && (bReady(r) || linkedTo(names(r).b))
    })
  } else bypass := 0.U
  var remaining = pending
  for(j <- lanes) {
    def open(group: Seq[Bool], cap: Int) = if (j<cap) true.B else count(group.take(j)) < cap.U
    val ports = Seq((load,open(ldOps,nl)),(store,open(stOps,ns)),(branch,open(brOps,nb)),
      (complex,open(mulOps,mul)),(fp,open(fpOps,nfp)),(divide,count(divOps.take(j)) < divCount))
    val resources = if(cfg.shoal) ports ++ fpTimes.indices.map(i =>
      (bits(classes.map(_(6+i))),true.B)) else ports
    val blocked = shared match {
      case None => union(ports.map { case (mask,ok) => Mux(ok,0.U(n.W),mask) })
      case Some(ctx) => union(resources.zipWithIndex.map { case ((mask,_),i) =>
        Mux(ctx.slot(j).blocked(i),mask,0.U(n.W))
      })
    }
    // Extra issue positions service non-basic classes. No ninth or tenth
    // basic ALU result can be produced, even when both harts have work.
    val laneMask = if(j < (p.pipes.simple+p.pipes.complex)/ways) Fill(n,1.U(1.W))
      else load | store | branch | complex | fp
    val ordinary = remaining & candidates & ~blocked & laneMask
    val extra = if(j>=half && cfg.chain) remaining & bypass & ~blocked & laneMask else 0.U(n.W)
    val grant = oldest(Mux(ordinary.orR,ordinary,extra))
    shared.foreach { ctx => ctx.slot(j).offer := run && (j<iw).B && grant.orR }
    selected(j) := Mux(shared.map(_.slot(j).grant).getOrElse(run && (j<iw).B),grant,0.U)
    linked(j) := !ordinary.orR && selected(j).orR
    issue(j) := selected(j).orR
    remaining = remaining & ~selected(j)
  }
  val alu = if(pooled) Seq.empty else lanes.map(_ => Module(new IntegerLane).io)
  def result(j: Int) = shared.map(_.slot(j).value).getOrElse(alu(j).value)
  def read(j: Int,t: UInt): UInt = {
    val v = operand(t)
    if(j < half || !cfg.chain) v else {
      val hits = (0 until half).map(k => sources(k) && src(k).dst === t)
      Mux(linked(j) && any(hits),Mux1H(hits,(0 until half).map(result)),v)
    }
  }
  val left = lanes.map(j => read(j,src(j).a))
  val right = lanes.map(j => read(j,src(j).b))
  val virtual = lanes.map(j => left(j)+Mux(req(j).store,X.immS(req(j).inst),X.immI(req(j).inst)))
  // Translate before alias tests, bank arbitration, forwarding, store
  // insertion and peer snooping. Zero on a miss is outside legal RAM.
  // The rejected entry only retries when it reaches the head. The precise
  // engine recomputes the original virtual address for its walk or trap.
  val addr = lanes.map { j =>
    val a = virtual(j)
    h.pages.map { v =>
      val physical = Mux(req(j).store,v.write.resolve(a),v.read.resolve(a))
      Mux(v.translated,physical,a)
    }.getOrElse(a)
  }
  val miss = Wire(Vec(w,Bool()))
  val actual = Wire(Vec(w,UInt(64.W)))
  val outcome = grove.map(_ => Wire(Vec(w,Bool())))
  for(j <- lanes) {
    val op = req(j)
    if(pooled) {
      val fall = X.next(op.pc,op.raw)
      val a = shared.get.slot(j)
      val kind = Cat(divOps(j),fpOps(j),mulOps(j),brOps(j),stOps(j),ldOps(j))
      a.kind := (if(cfg.shoal) Cat(Mux(fpOps(j),fpClass(op),0.U),kind) else kind)
      a.inst := op.inst
      a.a := left(j)
      a.b := right(j)
      a.c := operand(src(j).c)
      a.vector.foreach { v =>
        v.a := high(src(j).a)
        v.b := high(src(j).b)
        v.c := high(src(j).c)
        v.shape := h.vectors.get.config
      }
      a.tag := idx(j)
      a.pc := op.pc
      a.fall := fall
      actual(j) := Mux(op.control,a.target,fall)
    } else {
      val a = alu(j)
      a.i := op.inst
      a.a := left(j)
      a.b := right(j)
      a.pc := op.pc
      a.fall := X.next(op.pc,op.raw)
      actual(j) := Mux(op.control,a.target,a.fall)
    }
    // Correct history even when both directions reach the same PC. Use
    // the existing precise redirect to discard descendants of a bad bit.
    val wrongBit = outcome.map { r =>
      r(j) := shared.get.slot(j).taken
      when(brOps(j)) { resolved.get(idx(j)) := r(j) }
      direction.get.orR && op.op === 99.U && snapshots.get(idx(j)).choice =/= r(j)
    }
    miss(j) := brOps(j) && (actual(j) =/= op.prediction || wrongBit.getOrElse(false.B))
    when(issue(j)) { next(idx(j)) := actual(j) }
  }
  val rejected = union(lanes.map(j => Mux(miss(j),selected(j),0.U)))
  val redirect = oldest(rejected)
  cut := OHToUInt(redirect)
  target := Mux1H(lanes.map(j => (redirect & selected(j)).orR),actual)
  ahead := rejected.orR && !stop
  val squashed = bits(slots.map(i => ahead && older(cut,i.U(rb.W))))
  val keep = lanes.map(j => issue(j) && !stop && !(selected(j) & squashed).orR)

  // The same ports carry committed writes and side-effect-free probes.
  // Reserve the complete retirement prefix before assigning spare ports.
  // No combinational dependence on a memory response in preview/arbitration.
  val reserve = if(pooled) lanes.map(j => eligible(j) && binding(j) && popCredit(j))
    else lanes.map(j => run && j.U < used && (j < cw).B && binding(j) &&
      (0 to j).map(i => done(at(i)) && !bad(at(i))).reduce(_ && _))
  val portMask = bits(reserve)
  val aliases = lanes.map(j => sq.check(src(j).ticket,addr(j),req(j).func(1,0)))
  val legalMem = lanes.map(j => legal(addr(j),req(j).func(1,0)))
  val probe = Wire(Vec(w,UInt(w.W)))
  val conflict = Wire(Vec(w,Bool()))
  val transfer = Wire(Vec(w,Bool()))
  val error = Wire(Vec(w,Bool()))
  val raw = Wire(Vec(w,UInt(64.W)))
  val forwarded = Wire(Vec(w,Bool()))
  // The all-read control validates every load, including forwards.
  // Tide adds a selective reread to the ordinary snoop-based policy.
  val reservedReads = count(lanes.map(j => reserve(j) && d(j).load))
  var ports = ~portMask
  for(j <- lanes) {
    val op = req(j)
    val (ok,forward,data,_,ambiguous) = aliases(j)
    val tryEarly = tide.map { x =>
      x.trial(j) := passUnknown.get && ambiguous && ldOps(j) && legalMem(j)
      x.trial(j)
    }.getOrElse(false.B)
    val hit = ldOps(j) && legalMem(j) && (ok || tryEarly)
    val collisions = (0 until j).map(i => probe(i).orR && bank(addr(i)) === bank(addr(j)))
    val writer = any(lanes.map(k => reserve(k) && bank(addresses(k)) === bank(addr(j))))
    conflict(j) := hit && !forward && (writer || count(collisions) >= p.l1d.ports.U || !ports.orR)
    val budget = if(cfg.shared || pooled)
      (reservedReads +& count((0 until j).map(i => probe(i).orR))) < nl.U else true.B
    probe(j) := Mux(hit && !forward && !conflict(j) && budget,PriorityEncoderOH(ports),0.U)
    ports = ports & ~probe(j)
    val grant = (probe(j) & bits(io.data.map(_.ready))).orR
    val failure = (probe(j) & bits(io.data.map(_.error))).orR
    transfer(j) := hit && (forward || grant)
    forwarded(j) := hit && forward
    error(j) := (ldOps(j) && (!legalMem(j) || (grant && failure))) || (stOps(j) && aReady(idx(j)) && !legalMem(j))
    raw(j) := Mux(forward,data,Mux1H(probe(j).asBools,io.data.map(_.read)))
  }
  if(cfg.brook) {
    require(pooled && p.l1d.line == 64)
    val predictor = Module(new Brook(w)).io
    predictor.mode := anticipate.get
    predictor.device := io.deviceWord.get
    // A learned bare page is not authority for a virtual access.
    predictor.clear := resetWindow || !run || h.pages.map(_.translated).getOrElse(false.B)
    hint.get := predictor.hint
    for(j <- lanes) {
      val learn = predictor.retire(j)
      learn.valid := popLoads(j) && d(j).loadResult
      learn.bits.pc := d(j).pc
      learn.bits.address := savedAddress(at(j))
      learn.bits.size := d(j).func(1,0)
      learn.bits.value := value(before(j).dst)
      val returning = predictor.response(j)
      returning.valid := keep(j) && transfer(j) && !error(j) && req(j).loadResult
      returning.bits.pc := req(j).pc
      returning.bits.address := addr(j)
      returning.bits.size := req(j).func(1,0)
      returning.bits.value := loaded(raw(j),req(j))
    }
  }
  val usedPorts = union(probe)
  for(j <- lanes) {
    val port = io.data(j)
    val early = usedPorts(j)
    val choice = probe.map(_(j))
    val request = io.preview(j)
    request.valid := reserve(j) || early
    request.addr := Mux(early,Mux1H(choice,addr),addresses(j))
    request.store := reserve(j) && d(j).store
    request.size := Mux(early,Mux1H(choice,req.map(_.func(1,0))),d(j).func(1,0))
    request.data := wb(j).data
    port.valid := bind(j) || early
    port.address := request.addr
    port.write := bind(j) && d(j).store
    port.size := request.size
    port.data := request.data
    when(port.valid) {
      assert(request.valid && legal(port.address,port.size))
      assert(!(early && (bind(j) || port.write)))
    }
  }
  val setAddress = Wire(Vec(w,UInt(depth.W)))
  val setData = Wire(Vec(w,UInt(depth.W)))
  val complete = Wire(Vec(w,Bool()))
  val writes = collection.mutable.ArrayBuffer.empty[UInt]
  val updates = collection.mutable.ArrayBuffer.empty[UInt]
  def record(valid: Bool, k: UInt, dst: UInt, v: UInt): Unit = {
    when(valid) { value(dst) := v }
    writes += one(valid,dst,regs)
    updates += one(valid,k)
  }
  for(j <- lanes) {
    val k = idx(j)
    val ok = keep(j) && stOps(j)
    val key = sq.low(src(j).ticket)
    val a = ok && aReady(k) && !hasA(k)
    val b = ok && bReady(k) && !hasB(k)
    setAddress(j) := one(a,key,depth)
    setData(j) := one(b,key,depth)
    when(a) {
      sq.cells(key).address := addr(j)
      sq.cells(key).size := req(j).func(1,0)
    }
    when(b) { sq.cells(key).data := right(j) }
    when(keep(j) && ldOps(j)) { savedAddress(k) := addr(j) }
    val storeDone = (a || hasA(k)) && (b || hasB(k))
    val simple = !mulOps(j) && !fpOps(j)
    complete(j) := keep(j) && simple && (error(j) ||
      Mux(stOps(j),storeDone,!ldOps(j) || transfer(j)))
    val v = Mux(ldOps(j),loaded(raw(j),req(j)),result(j))
    record(complete(j),k,src(j).dst,v)
    pairs.foreach { x =>
      val peer = plus(k,1.U)
      val pipe = shared.get.slot(j)
      pipe.field.get := x.recipe(k)
      x.issue(j) := keep(j) && x.head(k)
      when(x.issue(j)) {
        assert(complete(j) && !error(j) && pending(peer) && x.tail(peer))
        assert(live(peer) && !squashed(peer) && Weave.matchPair(req(j),inst(peer)))
        assert(names(peer).a === src(j).dst && names(peer).dst =/= src(j).dst)
        next(peer) := X.next(inst(peer).pc,inst(peer).raw)
      }
      record(x.issue(j),peer,names(peer).dst,pipe.extracted.get)
    }
    when(keep(j) && simple) {
      assert(shared.map(_.slot(j).legal).getOrElse(alu(j).legal) || stOps(j) || ldOps(j))
    }
  }

  val fjord = if(cfg.fpTransfers) Some(IO(Output(new FjordCount(w)))) else None
  fjord.foreach { e =>
    // Retirements are architectural. Forwarding and replay are observations
    // at different boundaries and can include a subsequently flushed load.
    e.loads := count(lanes.map(j => popLoads(j) && d(j).fpLoad))
    e.stores := count(lanes.map(j => popStores(j) && d(j).fpStore))
    e.forwarded := count(lanes.map(j => keep(j) && req(j).fpLoad && forwarded(j)))
    e.replay := any(lanes.map(j => replay(j) && Fjord.eligible(d(j))))
    for(j <- lanes) {
      when(pop(j) && Fjord.eligible(d(j))) {
        assert(h.fs && !isV(d(j)) && !isFp(d(j)))
        assert(h.commit(j).fp === d(j).fpLoad && !h.commit(j).flags.orR)
      }
    }
  }

  // Divide grants reserve idle dividers first. A simultaneous product may
  // consume any remaining input, even when its paired divider is busy.
  var idle = freeDiv
  val divRoutes = lanes.map { j =>
    val g = Mux(divOps(j),PriorityEncoderOH(idle),0.U)
    idle = idle & ~g
    g
  }
  var products = ~union(divRoutes).pad(mul)
  val routes = lanes.map { j =>
    val g = Mux(mulOps(j) && !divOps(j),PriorityEncoderOH(products),0.U)
    products = products & ~g
    g | divRoutes(j)
  }
  val mulIssued = union(lanes.map(j => Mux(mulOps(j) || fpOps(j),selected(j),0.U)))
  opportunity.foreach { case (issued,eligible) =>
    val producers = lanes.map { j =>
      val launches = fpOps(j) && (classes(idx(j))(7) || classes(idx(j))(8))
      one(launches,src(j).dst,regs)
    }
    issued := union(producers)
    fastAcc.get := bits(lanes.map(j => (selected(j) & eligible).orR && !awakeNow(src(j).c) && !flush))
  }
  for(k <- m.indices) {
    val sel = routes.map(_(k))
    val unit = m(k)
    val in = unit.start
    unit.flush := flush
    in.valid := any(sel) && !flush
    in.bits.a := Mux1H(sel,left)
    in.bits.b := Mux1H(sel,right)
    in.bits.func := Mux1H(sel,req.map(_.func))
    in.bits.word := Mux1H(sel,req.map(_.inst(3)))
    in.bits.tag := Mux1H(sel,idx)
    for(out <- unit.result) {
      val r = out.bits.tag
      when(out.valid) { assert(waiting(r)) }
      record(out.valid,r,names(r).dst,out.bits.value)
    }
  }
  // Keep four independent product pipelines. Only the first two inputs
  // share an integer divider. No additional divide capability is inferred.
  for(k <- extraM.indices) {
    val sel = routes.map(_(dividers+k))
    val unit = extraM(k)
    unit.valid := any(sel) && !flush
    unit.kill := flush
    unit.tag := Mux1H(sel,idx)
    unit.a := Mux1H(sel,left)
    unit.b := Mux1H(sel,right)
    unit.narrow := Mux1H(sel,req.map(_.inst(3)))
    unit.func := Mux1H(sel,req.map(_.func(1,0)))
    when(unit.out.valid) { assert(waiting(unit.dest)) }
    record(unit.out.valid,unit.dest,names(unit.dest).dst,unit.out.bits)
  }
  for(k <- f.indices) {
    val sel = lanes.map(j => fpOps(j) && count(fpOps.take(j)) === k.U)
    val unit = f(k)
    unit.valid := any(sel) && !flush
    unit.cancel := flush
    unit.a := Mux1H(sel,left)
    unit.b := Mux1H(sel,right)
    unit.c := Mux1H(sel,src.map(t => operand(t.c)))
    unit.tag := Mux1H(sel,idx)
    unit.inst := Mux1H(sel,req.map(_.inst))
    unit.frm := h.frm
    val r = unit.out.bits.tag
    when(unit.out.valid) {
      assert(waiting(r))
      flags(r) := unit.out.bits.flags
    }
    record(unit.out.valid,r,names(r).dst,unit.out.bits.data)
  }

  shared.foreach { ctx =>
    ctx.flush := flush
    ctx.lateRead.foreach { queries =>
      for((q,k) <- queries.zipWithIndex) {
        val index = q.bits
        val source = names(index).c
        ctx.addend.get(k) := Cat(high(source),operand(source))
        when(q.valid) {
          assert(live(index) && waiting(index) && classes(index)(8))
          assert(awakeNow(source))
        }
      }
    }
    ctx.frm := h.frm
    for((reply,k) <- ctx.result.zipWithIndex) {
      val r = reply.bits.tag
      when(reply.valid) {
        assert(waiting(r) && !flush)
        if(k >= mul+dividers) {
          flags(r) := reply.bits.flags
          upper.foreach(_(names(r).dst) := reply.bits.high.get)
        }
      }
      record(reply.valid,r,names(r).dst,reply.bits.value)
    }
  }

  // Allocation spends one name per instruction. A non-writer returns its
  // unused name. A writer returns the previous version only at retirement.
  // The position-indexed free ring is unchanged by speculative allocation.
  val alloc = Wire(Vec(w,Bool()))
  val newSlots = lanes.map(j => plus(tail,j.U))
  val dest = newSlots.map(free(_))
  val capacity = if(cfg.basin) Some(IO(Input(new BasinCounts))) else None
  val usage = capacity.map(_ => IO(Output(new BasinCounts)))
  // Reserve one issue credit for every new instruction. Fold may return
  // it at the allocation edge. Do not speculate on same-edge frees.
  val available = capacity.map { cap =>
    require(pooled && n <= 255 && maxLoads <= 255 && depth <= 255)
    val occ = usage.get
    occ.live := used
    occ.unfinished := PopCount(pending | waiting)
    occ.controls := PopCount(live & branch)
    occ.loads := PopCount(live & load)
    occ.stores := sqTail - sqBase
    for((a,b,m) <- Seq((occ.live,cap.live,n), (occ.unfinished,cap.unfinished,n),
        (occ.controls,cap.controls,n), (occ.loads,cap.loads,maxLoads),
        (occ.stores,cap.stores,depth))) {
      assert(b > 0.U && b <= m.U)
      when(active) { assert(a <= b) }
    }
    val robCredit = cap.live - occ.live
    val issueCredit = cap.unfinished - occ.unfinished
    Mux(robCredit < issueCredit,robCredit,issueCredit)
  }.getOrElse(n.U-used)
  val singleInput = if(cfg.inlet) Some(IO(Output(Valid(new Arrival(grove.get))))) else None
  singleInput.foreach { q =>
    q.valid := single && run && !busy
    q.bits.pc := h.pc
    q.bits.raw := h.vectors.get.single.bits
    q.bits.target := h.pc + 4.U
    q.bits.path := 0.U.asTypeOf(q.bits.path)
    when(q.valid) {
      assert(front.available===1.U && front.out(0).inst===q.bits.raw)
    }
    when(single) { assert(!busy || used===1.U) }
  }
  val supply = front.available
  shared.foreach { ctx =>
    val can = Mux(supply < available,supply,available)
    ctx.wantPush := Mux(run && !flush,Mux(can < limit.U,can,limit.U),0.U)
  }
  val ins = front.out
  val pushStores = lanes.map(j => alloc(j) && ins(j).store)
  val pushLoads = lanes.map(j => alloc(j) && ins(j).load)
  val loads = PopCount(live & load)
  val stores = sqTail-sqBase
  val ticket = lanes.map(j => sqTail + count(pushStores.take(j)))
  val copies = erase.map(_ => Wire(Vec(w,UInt(tb.W))))
  val namesForStore = prediction.map(_ => Wire(Vec(w,UInt(tb.W))))
  var ratNext: Vec[UInt] = rat
  var stackNext: Links = dispatched
  var admit = run && !flush
  for(j <- lanes) {
    val op = ins(j)
    val k = newSlots(j)
    val t = dest(j)
    val rd = name(op)
    val checkpoint = capacity.map { cap =>
      val entering = (0 until j).map(i => alloc(i) && ins(i).control)
      !op.control || (usage.get.controls +& count(entering)) < cap.controls
    }.getOrElse(true.B)
    val space = checkpoint &&
      (!op.store || (stores +& count(pushStores.take(j))) < capacity.map(_.stores).getOrElse(depth.U)) &&
      (!op.load || (loads +& count(pushLoads.take(j))) < capacity.map(_.loads).getOrElse(maxLoads.U))
    val granted = shared.map(c => admit && j.U < c.push).getOrElse(admit)
    alloc(j) := granted && (j < limit).B && j.U < available && j.U < supply && space
    admit = alloc(j)
    copies.foreach(_(j) := ratNext(group(Cat(false.B,Mux(Fold.sourceB(op),op.r2,op.r1)))))
    namesForStore.foreach(_(j) := ratNext(group(Cat(op.fpStore,op.r2))))
    val nextMap = WireDefault(ratNext)
    when(alloc(j) && rd.orR) { nextMap(rd) := t }
    stackNext = Links.step(stackNext,op,alloc(j))
    when(alloc(j)) {
      val r = names(k)
      val fop = isFp(op)
      val vec = isV(op)
      def vectorName(v: UInt,normal: UInt) = if(cfg.inlet) Mux(vec,Cat(2.U(2.W),v),normal) else normal
      r.a := ratNext(vectorName(op.inst(24,20),Cat(fop,op.r1)))
      val second = Cat(fop || op.fpStore,Mux(fop,op.inst(24,20),op.r2))
      val other = vectorName(op.inst(19,15),second)
      r.b := ratNext(if(cfg.shoal) Mux(op.root || (vec && Inlet.sqrt(op.inst)) || round(op),0.U,other) else second)
      // The old vd supplies a fused accumulator and any preserved elements.
      // A full-width nonaccumulating op has no false vd dependence.
      val preserve = h.vectors.map(v => v.config.start.orR ||
        v.config.vl =/= Mux(v.config.half,8.U,Mux(v.config.wide,2.U,4.U)) || Inlet.accumulate(op.inst) || round(op)).getOrElse(false.B)
      r.c := ratNext(Mux(vec && !preserve,0.U,vectorName(op.rd,Mux(op.fusion,Cat(true.B,op.inst(31,27)),0.U))))
      r.dst := t
      r.old := Mux(rd.orR,ratNext(rd),t)
      r.ticket := ticket(j)
      inst(k) := op
      val kind = Cat(op.complex && op.func(2),fop || vec,op.complex,op.control,op.store,op.load)
      classes(k) := (if(cfg.shoal) Cat(fpClass(op),kind) else kind)
      when(op.control) { maps(k) := nextMap; stacks(k) := stackNext }
      assert(t.orR)
    }
    ratNext = nextMap
  }
  // An older store's data name survives at least through its retirement
  // edge. A writer younger than the store cannot free that name sooner.
  // Check same-bundle writes separately: a fresh name still carries its
  // previous ready bit until the allocation edge.
  val published = prediction.map { r =>
    var source = r.tags(sq.low(sqTail-1.U))
    var present = stores.orR
    for(j <- lanes) {
      val shadow = any((0 until j).map(i => alloc(i) && dest(i) === source.phys))
      val named = present && ready(source.phys) && !shadow
      val forwardedValue = loaded(operand(source.phys),ins(j))
      r.suggest(j,policy.get,ins(j),source,named,forwardedValue)
      when(alloc(j)) {
        r.guesses(newSlots(j)) := r.guess(j)
        when(r.guess(j).valid) {
          assert(ins(j).load && ins(j).loadResult)
          value(dest(j)) := r.guess(j).value
        }
      }
      val candidate = Wire(new RelaySource(tb))
      candidate.size := ins(j).func(1,0)
      candidate.pc := ins(j).pc
      candidate.phys := namesForStore.get(j)
      when(pushStores(j)) { r.tags(sq.low(ticket(j))) := candidate }
      source = Mux(pushStores(j),candidate,source)
      present = present || pushStores(j)
    }
    union(lanes.map(j => one(alloc(j) && r.guess(j).valid,dest(j),regs)))
  }
  // A folded instruction still consumes a ROB position, a physical
  // register and an ordinary retirement credit. Mark it complete at
  // allocation. Never rely on a stale ready bit from a recycled tag.
  val shortcut = erase.map { enable =>
    val source = copies.get
    val candidate = lanes.map(j => alloc(j) && enable(0) && Fold.move(ins(j)))
    val newer = lanes.map(j => any((0 until j).map(i => alloc(i) && dest(i) === source(j))))
    val blocked = lanes.map(j => !ready(source(j)))
    val take = lanes.map(j => candidate(j) && !newer(j) && !blocked(j))
    val constant = lanes.map(j => alloc(j) && enable(1) && Fold.literal(ins(j)))
    val bypassed = lanes.map(j => take(j) || constant(j))
    val which = Mem(n,UInt(2.W))
    for(j <- lanes) {
      val k = newSlots(j)
      val d = ins(j)
      when(alloc(j)) { which(k) := Cat(constant(j),take(j)) }
      when(bypassed(j)) {
        assert(!(take(j) && constant(j)))
        assert(d.rd.orR && !(d.floating || d.control || d.load || d.store || d.complex))
        next(k) := X.next(d.pc,d.raw)
        value(dest(j)) := Mux(take(j),operand(source(j)),Fold.constant(d))
      }
    }
    val e = removed.get
    e.possible := count(candidate)
    e.fresh := count(lanes.map(j => candidate(j) && newer(j)))
    e.unready := count(lanes.map(j => candidate(j) && !newer(j) && blocked(j)))
    e.moves := count(take)
    e.literals := count(constant)
    val retiring = at.map(k => which(k))
    e.keptMoves := count(lanes.map(j => pop(j) && retiring(j)(0)))
    e.keptLiterals := count(lanes.map(j => pop(j) && retiring(j)(1)))
    assert(e.possible === e.fresh +& e.unready +& e.moves)
    (union(lanes.map(j => one(bypassed(j),newSlots(j)))),
      union(lanes.map(j => one(bypassed(j),dest(j),regs))))
  }
  val pushed = PopCount(alloc)
  front.take := Mux(single,0.U,pushed)
  io.demand.foreach { port =>
    val sequence = RegInit(1.U(40.W))
    val identities = Mem(n,UInt(40.W))
    require(rb<=8)
    for(j <- lanes) {
      when(alloc(j)) { identities(newSlots(j)) := sequence+j.U }
      val index = Mux(usedPorts(j),Mux1H(probe.map(_(j)),idx),at(j))
      // 0 early load, 1 validation read, 2 store.
      val phase = Mux(usedPorts(j),0.U,Mux(d(j).store,2.U,1.U))
      port(j) := Cat(identities(index),index.pad(8),phase)
    }
    sequence := sequence + pushed
    assert(sequence =/= 0.U)
  }
  val released = union(lanes.map(j => one(pop(j),at(j))))
  val admitted = union(lanes.map(j => one(alloc(j),newSlots(j))))
  val spent = union(lanes.map(j => one(alloc(j),dest(j),regs)))
  val reserved = union(lanes.map(j => one(pushStores(j),sq.low(ticket(j)),depth)))
  val failed = union(lanes.map(j => one(complete(j) && error(j),idx(j))))
  val finished = union(updates.toSeq)
  val wrote = union(writes.toSeq)
  val stay = ~(squashed | released)
  tide.foreach { x =>
    val early = lanes.map(j => x.trial(j) && keep(j) && transfer(j) && !error(j))
    val made = union(lanes.map(j => one(early(j),idx(j))))
    x.owed := Mux(resetWindow,0.U,(x.owed | made) & stay)
    assert(!(x.owed & ~(live & load & done)).orR)
    val e = disambiguation.get
    val attempts = lanes.map(j => keep(j) && ldOps(j) && legalMem(j))
    def checkAt(j: Int) = bind(j) && d(j).load && x.owed(at(j))
    e.unknown := count(lanes.map(j => attempts(j) && aliases(j)._4))
    e.eligible := count(lanes.map(j => attempts(j) && aliases(j)._5))
    e.started := count(early)
    e.probes := count(lanes.map(checkAt))
    e.clean := count(lanes.map(j => popLoads(j) && x.owed(at(j))))
    e.changed := PopCount(x.mismatch)
    e.faults := count(lanes.map(j => checkAt(j) && io.data(j).ready && io.data(j).error))
    e.waiting := PopCount(x.owed)
    assert(e.started <= e.eligible && e.eligible <= e.unknown)
  }
  poisoned.foreach { state => state := Mux(resetWindow,0.U,stale & stay) }
  front.start.valid := (start && !single) || ahead
  front.start.bits := Mux(start,h.pc,target)
  front.stack := Mux(start,committed,stacks(cut))
  front.cancel := stop || single
  grove.foreach { c =>
    val port = front.predictorBus.get
    port.mode := direction.get
    val savedPath = snapshots.get
    val committedHistory = RegInit(0.U(c.width.W))
    port.committed := committedHistory
    var history = committedHistory
    val current = at.map(k => savedPath(k))
    val dirs = lanes.map(j => pop(j) && d(j).op === 99.U)
    val actualDir = at.map(k => resolved.get(k))
    val observedTaken = current.map(_.choice)
    // Cairn uses one tagged training write per hart and clock, as before.
    // Only a retiring conditional may take that write. Choosing a later
    // one requires its own pre-branch history, including older outcomes on
    // this edge. Never train a younger, merely resolved branch on a squash.
    port.selection.foreach { chosen =>
      val eligible = bits(dirs)
      val missed = bits(lanes.map(j => dirs(j) && observedTaken(j) =/= actualDir(j)))
      val promote = preferError.get && direction.get.orR && missed.orR
      val writer = PriorityEncoderOH(Mux(promote,missed,eligible))
      chosen.writer := writer
      chosen.before := Mux(promote,Mux1H(writer,current.map(_.before)),committedHistory)
      trainingSlot.get := writer
      assert(PopCount(writer) === eligible.orR.asUInt)
      assert(!(writer & ~eligible).orR)
      when(promote) { assert((writer & missed).orR) }
    }
    for(j <- lanes) {
      when(alloc(j) && ins(j).control) { savedPath(newSlots(j)) := port.out(j) }
      // Every retiring conditional must have seen the committed prefix.
      // This checks FIFO fall-through, same-edge updates and recovery.
      when(dirs(j)) {
        assert(current(j).before === history)
        assert(front.train(j).valid && !front.train(j).bits.jalr)
        port.selection.foreach { x => when(x.writer(j)) { assert(x.before === history) } }
      }
      history = Mux(dirs(j),Cat(history(c.width-2,0),front.train(j).bits.taken),history)
    }
    committedHistory := history
    val saved = savedPath(cut).before
    val b = inst(cut)
    val taken = Mux1H(lanes.map(j => (redirect & selected(j)).orR),outcome.get.toSeq)
    val actualTaken = Mux(direction.get.orR,taken,target =/= X.next(b.pc,b.raw))
    val repaired = Mux(b.op === 99.U,Cat(saved(c.width-2,0),actualTaken),saved)
    port.restart := Mux(start,committedHistory,repaired)
    val stats = observed.get
    def events(f: Int => Bool) = bits(lanes.map(j => dirs(j) && f(j)))
    stats.branches := bits(dirs)
    stats.taken := events(j => actualDir(j))
    stats.wrong := events(j => observedTaken(j) =/= actualDir(j))
    stats.localWrong := events(j => current(j).base =/= actualDir(j))
    stats.tageWrong := events(j => current(j).tage =/= actualDir(j))
    stats.scWrong := events(j => current(j).corrected =/= actualDir(j))
    stats.fixed := events(j => current(j).tage =/= actualDir(j) && current(j).corrected === actualDir(j))
    stats.harmed := events(j => current(j).tage === actualDir(j) && current(j).corrected =/= actualDir(j))
    stats.provider := events(j => current(j).provider.orR)
    stats.alternate := events(j => current(j).alternate)
    stats.trained := dirs.reduce(_ || _)
    stats.repaired := ahead
  }
  head := plus(head,consumed)
  tail := plus(tail,pushed)
  used := used + pushed - consumed
  pairs.foreach { x =>
    val joined = (0 until w-1).map(j => combine.get && alloc(j) && alloc(j+1) &&
      Weave.matchPair(ins(j),ins(j+1)))
    val first = union(joined.zipWithIndex.map { case (yes,j) =>
      when(yes) { x.recipe(newSlots(j)) := Weave.recipe(ins(j),ins(j+1)) }
      one(yes,newSlots(j))
    })
    val second = union(joined.zipWithIndex.map { case (yes,j) => one(yes,newSlots(j+1)) })
    assert(!(first & second).orR && !(x.head & x.tail).orR)
    when(resetWindow) { x.head := 0.U; x.tail := 0.U }
      .otherwise { x.head := (x.head & stay) | first; x.tail := (x.tail & stay) | second }
    val e = compound.get
    e.allocated := count(joined)
    e.issued := PopCount(x.issue)
    e.retired := bits(lanes.map(j => pop(j) && x.tail(at(j))))
    val partsA = setAddress.map(_.orR)
    val partsD = setData.map(_.orR)
    e.addresses := count(partsA)
    e.data := count(partsD)
    e.stores := count(lanes.map(j => keep(j) && stOps(j)))
    e.together := count(lanes.map(j => partsA(j) && partsD(j)))
    e.links := count(lanes.map(j => keep(j) && brOps(j) && req(j).rd.orR))
    assert(e.addresses +& e.data === e.stores +& e.together)
  }
  val bornDone = shortcut.map(_._1).getOrElse(0.U(n.W))
  val bornReady = shortcut.map(_._2).getOrElse(0.U(regs.W))
  done := (done | finished | bornDone) & stay
  bad := (bad | failed) & stay
  pending := ((pending & ~mulIssued & ~finished) | (admitted & ~bornDone)) & stay
  waiting := (waiting | mulIssued) & ~finished
  val awake = ((ready | wrote) & ~spent) | bornReady
  val filled = written | wrote | bornReady
  ready := published.map(mask => awake | mask).getOrElse(awake)
  written := published.map(mask => filled | mask).getOrElse(filled)
  prediction.foreach { r =>
    val pub = published.get
    if(fold) {
      assert(!(pub & bornReady).orR)
      assert(!(bornDone & (done | pending | waiting)).orR)
      assert(!(bornReady & ~spent).orR)
    }
    val accepted = lanes.map(j => popLoads(j) && d(j).loadResult)
    val actualValue = before.map(x => value(x.dst))
    r.train(resetWindow,accepted,d,at.map(savedAddress(_)),actualValue)
    r.prior := latest.get
    r.tentative := (r.tentative & ~spent & ~wrote) | pub
    when(resetWindow) { r.prior.valid := false.B; r.tentative := 0.U }
    val stats = events.get
    val wrong = lanes.map(j => replay(j) && !bad(at(j)) && r.reject(j))
    def total(test: Int => Bool) = count(lanes.map(test))
    stats.value := total(j => alloc(j) && r.guess(j).vp)
    stats.rename := total(j => alloc(j) && r.guess(j).mr)
    stats.verifiedV := total(j => popLoads(j) && r.check(j).vp)
    stats.verifiedR := total(j => popLoads(j) && r.check(j).mr)
    stats.wrongV := total(j => wrong(j) && r.check(j).vp)
    stats.wrongR := total(j => wrong(j) && r.check(j).mr)
    stats.wrongAddr := total(j => wrong(j) && r.badLink(j))
    stats.consumers := total(j => issue(j) &&
      (r.tentative(src(j).a) || r.tentative(src(j).b)))
    when(active) {
      assert(!(pub & wrote).orR && !(r.tentative & ~ready).orR)
      for(j <- lanes) {
        when(popLoads(j)) { assert(!r.reject(j)) }
        when(wrong(j)) { assert(!pop.drop(j).reduce(_ || _)) }
      }
    }
  }
  rat := ratNext
  dispatched := stackNext
  sq.address := (sq.address | union(setAddress)) & ~reserved
  sq.data := (sq.data | union(setData)) & ~reserved
  sqBase := sqBase + PopCount(popStores)
  sqTail := sqTail + PopCount(pushStores)
  when(ahead) {
    // An older slow operation survives by re-issue, never by accepting
    // a late response whose physical name may already have been recycled.
    pending := (pending | waiting) & ~finished & stay
    waiting := 0.U
    rat := maps(cut)
    dispatched := stacks(cut)
    sqTail := names(cut).ticket
    tail := plus(cut,1.U)
    used := distance(cut) +& 1.U - consumed
    assert(live(cut) && !done(cut) && !released(cut))
  }
  when(resetWindow) {
    used := 0.U; head := 0.U; tail := 0.U
    done := 0.U; bad := 0.U; pending := 0.U; waiting := 0.U
    sqBase := 0.U; sqTail := 0.U
    ready := first64; written := 0.U
    for(i <- 0 until mapped) rat(i) := i.U
    for(i <- slots) free(i) := (mapped+i).U
    dispatched := committed
  }
  when(active) {
    assert((pending | done | waiting) === live)
    assert(!(pending & done).orR && !(waiting & (pending | done)).orR)
    assert(stores === PopCount(live & store))
    assert(stores <= depth.U && used <= n.U && loads <= maxLoads.U)
    assert(!rat(0).orR && ready(0) && !(wrote & spent).orR)
  }

  val stat = io.stats
  stat.running := active
  stat.dispatch := alloc.asUInt
  stat.issue := issue.asUInt
  stat.floating := bits(fpOps)
  stat.multiply := bits(mulOps)
  stat.branches := bits(brOps)
  stat.paired := front.paired
  stat.checked := front.checked
  stat.discard := front.discard
  stat.learned := false.B
  stat.redirect := ahead
  stat.precise := stop && !abort
  stat.starvation := run && !supply.orR
  stat.blocked := bits(conflict)
  stat.robFull := run && (capacity.map(_.live).getOrElse(n.U) - used) < limit.U
  stat.iqFull := capacity.map(c => usage.get.unfinished === c.unfinished).getOrElse(pending.andR)
  stat.lsqFull := run && (stores === capacity.map(_.stores).getOrElse(depth.U) ||
    loads === capacity.map(_.loads).getOrElse(maxLoads.U))
  stat.rows := used
  stat.wrap := pushed.orR && plus(tail,pushed) < tail
  stat.checkpoints := PopCount(live & branch)
  stat.memory := any(conflict)
  val detail = stat.detail.get
  detail.probe := usedPorts
  detail.loads := bits(popLoads)
  detail.forwarded := bits(forwarded)
  detail.links := linked.asUInt
  detail.retry := bits(lanes.map(j => ldOps(j) && !transfer(j) && !error(j)))
  detail.waiting := PopCount(pending)
  detail.ready := PopCount(candidates)
  detail.queued := supply
  detail.credit := available
  detail.supply := pushed
  detail.stores := stores
  val firstBlocked = plus(head,consumed)
  detail.head := Mux(!active,0.U,Mux(consumed === cw.U,1.U,Mux(consumed === used,2.U,
    Mux(waiting(firstBlocked),3.U,Mux(done(firstBlocked),4.U,
      Mux(load(firstBlocked),5.U,Mux(store(firstBlocked),6.U,Mux(branch(firstBlocked),7.U,8.U))))))))
}
