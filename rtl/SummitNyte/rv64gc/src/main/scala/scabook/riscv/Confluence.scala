// Licensed under the Solderpad Hardware License v 2.1
package scabook.riscv

import chisel3._
import chisel3.util._

// Two independent speculative histories. Each can nominate work for every
// physical slot. The winning thread is also the return route for that slot.
class HighHalf extends Bundle {
  val a = UInt(64.W)
  val b = UInt(64.W)
  val c = UInt(64.W)
  val shape = new VShape
}
class Nomination(rb: Int, weave: Boolean, extra: Int, inlet: Boolean) extends Bundle {
  val vector = if(inlet) Some(Output(new HighHalf)) else None
  val offer = Output(Bool())
  val grant = Input(Bool())
  val blocked = Input(UInt((6+extra).W))
  val kind = Output(UInt((6+extra).W)) // divide, FP, M, branch, store, load
  val inst = Output(UInt(32.W))
  val pc = Output(UInt(64.W))
  val fall = Output(UInt(64.W))
  val a = Output(UInt(64.W))
  val b = Output(UInt(64.W))
  val c = Output(UInt(64.W))
  val tag = Output(UInt(rb.W))
  val field = if(weave) Some(Output(new FieldSelect)) else None
  val extracted = if(weave) Some(Input(UInt(64.W))) else None
  val value = Input(UInt(64.W))
  val target = Input(UInt(64.W))
  val taken = Input(Bool())
  val legal = Input(Bool())
}
class ReturnWord(rb: Int, inlet: Boolean) extends Bundle {
  val high = if(inlet) Some(UInt(64.W)) else None
  val tag = UInt(rb.W)
  val value = UInt(64.W)
  val flags = UInt(5.W)
}
class ContextPort(p: Summit) extends Bundle {
  private val w = p.width.issue
  private val rb = log2Ceil(p.rob)
  private val shoal = p.packing.exists(_.shoal)
  private val inlet = p.packing.exists(_.inlet)
  val slot = Vec(w,new Nomination(rb,p.packing.exists(_.weave),
    if(inlet) Cove.times(p.packing.get).size else if(shoal) Shoal.times.size else 0,inlet))
  // The issue-side bypass sees only registered arithmetic results, free
  // of any dependency on the redirect produced by this clock's winners.
  val previewCount = p.pipes.floating + p.packing.filter(_.rapids).map(_.products).getOrElse(0)
  val preview = if(shoal) Some(Input(Vec(previewCount,Valid(new ReturnWord(rb,inlet))))) else None
  // A return reservation and ROB identity survive until the addend
  // arrives at the second registered FMA boundary.
  val lateRead = if(p.packing.exists(_.lateAcc))
    Some(Input(Vec(p.pipes.floating,Valid(UInt(rb.W))))) else None
  val addend = lateRead.map(_ => Output(Vec(p.pipes.floating,UInt(128.W))))
  val flush = Output(Bool())
  val frm = Output(UInt(3.W))
  val result = Input(Vec(p.packing.get.products+p.pipes.complex+p.pipes.floating,Valid(new ReturnWord(rb,inlet))))
  val wantPush = Output(UInt(log2Ceil(w+1).W))
  val wantPop = Output(UInt(log2Ceil(w+1).W))
  val push = Input(UInt(log2Ceil(w+1).W))
  val pop = Input(UInt(log2Ceil(w+1).W))
  val snoop = Input(Vec(p.pipes.stores,Valid(UInt(61.W))))
  val hasStore = Output(Bool())
  val peerStore = Input(Bool())
  val recheck = Input(Bool())
  val rejected = Output(Bool())
  val examined = Output(UInt(w.W))
}

// Per-clock arbitration of the shared pipes. Each local search sees
// the global remaining port counts, including grants to its sibling.
class SharedExecution(p: Summit) extends Module {
  private val w = p.width.issue
  private val rb = log2Ceil(p.rob)
  private val nm = p.packing.get.products
  private val nd = p.pipes.complex
  private val nf = p.pipes.floating
  val io = IO(new Bundle {
    val prefer = Input(Bool())
    val ctx = Flipped(Vec(2,new ContextPort(p)))
    val serial = Input(Vec(2,Bool()))
    val recheck = Input(Bool())
    val updates = Input(Vec(2,Vec(p.pipes.stores,Valid(UInt(61.W)))))
  })
  val ctx = io.ctx
  private val rapids = p.packing.exists(_.rapids)
  val divide = Seq.fill(nd) {
    val lane: DivisionInterface = if(rapids) Module(new RapidsDivide) else Module(new QuotientLane)
    lane.io
  }
  val free = VecInit(divide.map(d => !d.busy)).asUInt
  val limits = Seq(p.pipes.loads.U,p.pipes.stores.U,p.pipes.branch.U,nm.U,nf.U,PopCount(free))
  val lanes = 0 until w
  val shoal = p.packing.exists(_.shoal)
  private val inlet = p.packing.exists(_.inlet)
  require(!inlet || shoal)
  private val binary16 = p.packing.exists(_.binary16)
  private val roots = if(inlet) Some(Module(new InletRoots(rb+1,binary16)).io) else None
  val rounds = p.packing.map(_.rounds).getOrElse(0)
  val details = if(inlet) Cove.times(p.packing.get) else if(shoal) Shoal.times else Seq.empty[Int]
  val kind = Wire(Vec(w,UInt((6+details.size).W)))
  val owner = Wire(Vec(w,Bool()))
  val selected = Wire(Vec(w,Bool()))
  val args = Wire(Vec(w,new Bundle {
    val vector = if(inlet) Some(new HighHalf) else None
    val inst = UInt(32.W)
    val a = UInt(64.W)
    val b = UInt(64.W)
    val c = UInt(64.W)
    val frm = UInt(3.W)
    val tag = UInt((rb+1).W)
  }))
  require((w==8 || w==10) && p.threads==1 && w==p.width.dispatch && w==p.width.retire)
  require(p.pipes.stores==2 && nm>=nd)
  for(t <- 0 until 2) {
    val here = ctx(t)
    val peer = ctx(1-t)
    def quota(other: UInt) = Mux(other < (w/2).U,w.U-other,(w/2).U)
    here.push := quota(peer.wantPush)
    here.pop := quota(Mux(io.serial(1-t),1.U,peer.wantPop))
    here.snoop := io.updates(1-t)
    here.peerStore := peer.hasStore
    here.recheck := io.recheck
  }
  // A physical pipe accepts one instruction and has one write port.
  // due[k](d-1) means that edge now+d is reserved. Canceled cohorts
  // age out normally. They can cost a slot, never corrupt a new owner.
  private val due = if(shoal) Seq.fill(nf)(RegInit(0.U(details.max.W))) else Seq.empty
  val assigned = if(shoal) Some(Wire(Vec(w,UInt(nf.W)))) else None
  val pairMask = "b110000".U(6.W)
  var available = roots.map(r => Mux(r.busy,~pairMask,Fill(nf,1.U(1.W)))).getOrElse(Fill(nf,1.U(1.W)))
  for(j <- lanes) {
    val x = ctx(0).slot(j)
    val y = ctx(1).slot(j)
    val basic = VecInit(limits.indices.map { k =>
      val used = if(j==0) 0.U else PopCount((0 until j).map(i => kind(i)(k)))
      used >= limits(k)
    }).asUInt
    val blocked = if(shoal) {
      require(nf==6)
      // Place short operations on the first four pipes preferentially.
      // The two high-numbered pipes can also start divide and sqrt.
      // Scalar D and packed H both take 13 clocks. Reserve by class,
      // never by delay alone, since only the latter needs both starts.
      val choices = details.zipWithIndex.map { case (d,index) =>
        if(Delta.paired(index))
          Mux((available & pairMask) === pairMask && !due(nf-2)(d-1),16.U(nf.W),0.U(nf.W))
        else available & VecInit(due.indices.map(k => (if(index==9) k < rounds else d <= 4 || k >= nf-2).B && !due(k)(d-1))).asUInt
      }
      val wanted = kind(j)(details.size+5,6)
      val route = PriorityEncoderOH(Mux1H(wanted.asBools,choices))
      assigned.get(j) := route
      val paired = if(inlet) details.indices.filter(Delta.paired).map(i => wanted(i)).reduce(_ || _) else false.B
      val occupied = Mux(paired,pairMask,route)
      available = available & ~occupied
      assert(PopCount(wanted) === kind(j)(4) && route.orR === kind(j)(4))
      Cat(VecInit(choices.map(m => !m.orR)).asUInt,basic)
    } else basic
    x.blocked := blocked
    y.blocked := blocked
    val first = io.prefer ^ (j%2==1).B
    owner(j) := y.offer && (first || !x.offer)
    selected(j) := x.offer || y.offer
    x.grant := selected(j) && !owner(j)
    y.grant := owner(j)
    kind(j) := x.kind | y.kind
    assert(!(x.grant && y.grant) && !(kind(j) & blocked).orR)
    val a = args(j)
    def pick(u: UInt,v: UInt) = Mux(owner(j),v,u)
    a.vector.foreach(_ := Mux(owner(j),y.vector.get,x.vector.get))
    a.inst := pick(x.inst,y.inst)
    a.a := pick(x.a,y.a)
    a.b := pick(x.b,y.b)
    a.c := pick(x.c,y.c)
    a.frm := pick(ctx(0).frm,ctx(1).frm)
    a.tag := Cat(owner(j),pick(x.tag,y.tag))
    val alu = Module(new IntegerLane).io
    alu.a := a.a
    alu.b := a.b
    alu.i := a.inst
    alu.pc := pick(x.pc,y.pc)
    alu.fall := pick(x.fall,y.fall)
    if(p.packing.exists(_.weave)) {
      // The same eight shared basic slots own the intermediate and the
      // low-field paths. Neither context has a hidden private shifter.
      val field = Mux(owner(j),y.field.get,x.field.get)
      val extracted = if(j<p.pipes.simple+p.pipes.complex)
        Weave.extract(a.a,field) else 0.U(64.W)
      x.extracted.get := extracted
      y.extracted.get := extracted
    }
    for(r <- Seq(x,y)) {
      r.value := alu.value
      r.target := alu.target
      r.taken := alu.taken
      r.legal := alu.legal
    }
  }
  // A redirect cancels only the corresponding context. Carry its kill
  // history through the fixed latency. A new occupant cannot receive a
  // pre-redirect result even when the same slot number is reused.
  val flush = ctx.map(_.flush)
  val history = flush.map { kill =>
    val depth = if(shoal) details.max-1 else 6
    val past = RegInit(0.U(depth.W))
    past := Cat(past(depth-2,0),kill)
    past
  }
  def deliver(port: Int, valid: Bool, tag: UInt, v: UInt, flags: UInt, latency: Int): Unit = {
    require(latency >= 1 && latency <= 7, "extend the per-context cancellation history for a longer pipe")
    for(t <- 0 until 2) {
      val out = ctx(t).result(port)
      val dead = if(latency==1) false.B else history(t)(latency-2,0).orR
      out.valid := valid && tag(rb)===t.U && !flush(t) && !dead
      out.bits.tag := tag(rb-1,0)
      out.bits.value := v
      out.bits.high.foreach(_ := 0.U)
      out.bits.flags := flags
    }
  }
  def send(route: Seq[Bool]) = {
    assert(PopCount(route)<=1.U)
    val arg = Mux1H(route,args)
    (route.reduce(_ || _) && !Mux(arg.tag(rb),flush(1),flush(0)),arg)
  }
  var idle = free
  val divides = lanes.map { j =>
    val take = Mux(kind(j)(5),PriorityEncoderOH(idle),0.U)
    idle = idle & ~take
    take
  }
  var products = ~divides.reduce(_ | _).pad(nm)
  val grants = lanes.map { j =>
    val take = Mux(kind(j)(3) && !kind(j)(5),PriorityEncoderOH(products),0.U)
    products = products & ~take
    take
  }
  for(k <- 0 until nm) {
    val (valid,a) = send(grants.map(_(k)))
    val lane: ProductInterface = if(rapids) Module(new RapidsProduct(rb+1))
                                 else Module(new ProductLane(rb+1))
    val prod = lane.io
    prod.valid := valid
    prod.kill := false.B
    prod.a := a.a
    prod.b := a.b
    prod.func := a.inst(13,12)
    prod.narrow := a.inst(3)
    prod.tag := a.tag
    if(rapids) {
      // The low product is forwarded on the second edge, including
      // sign extension for MULW. The high half is read after writeback.
      // One return per pipe, even for back-to-back high and low products.
      val low = ShiftRegister(!prod.func.orR,2)
      for(t <- 0 until 2) {
        val bypass = ctx(t).preview.get(nf+k)
        bypass.valid := prod.out.valid && prod.dest(rb)===t.U && !history(t)(0) && low
        bypass.bits.tag := prod.dest(rb-1,0)
        bypass.bits.value := prod.out.bits
        bypass.bits.flags := 0.U
        bypass.bits.high.foreach(_ := 0.U)
      }
      deliver(k,prod.out.valid,prod.dest,prod.out.bits,0.U,2)
    } else deliver(k,prod.out.valid,prod.dest,prod.out.bits,0.U,4)
  }
  for(k <- 0 until nd) {
    val (valid,a) = send(divides.map(_(k)))
    val d = divide(k)
    val dest = RegEnable(a.tag,valid)
    d.start := valid
    d.kill := d.busy && Mux(dest(rb),flush(1),flush(0))
    d.a := a.a
    d.b := a.b
    d.narrow := a.inst(3)
    d.rem := a.inst(13)
    d.unsigned := a.inst(12)
    assert(!(d.busy && valid))
    deliver(nm+k,d.out.valid,dest,d.out.bits,0.U,1)
  }
  if(shoal) for(k <- 0 until nf) {
    val route = assigned.get.map(_(k))
    val (valid,a) = send(route)
    val booking = Mux1H(route,kind.map(bits => bits(details.size+5,6)))
    val dates = Mux1H(booking.asBools,details.map(d => (BigInt(1) << (d-1)).U(details.max.W)))
    assert(!(due(k) & dates).orR)
    due(k) := (due(k) | dates) >> 1
    val returns = if(inlet) {
      val q = Wire(new InletArgs(rb+1))
      val ext = a.vector.get
      q.a := Cat(ext.a,a.a)
      q.b := Cat(ext.b,a.b)
      q.c := Cat(ext.c,a.c)
      q.inst := a.inst
      q.frm := a.frm
      q.shape := ext.shape
      q.tag := a.tag
      val short = Module(new InletShort(rb+1,p.packing.exists(_.lateAcc),binary16)).io
      short.addend.foreach { x =>
        val launched = ShiftRegister(valid && booking(2),2,false.B,true.B)
        val dest = ShiftRegister(a.tag,2)
        for(t <- 0 until 2) {
          val sample = ctx(t).lateRead.get(k)
          sample.bits := dest(rb-1,0)
          sample.valid := launched && dest(rb)===t.U && !history(t)(0) && !flush(t)
        }
        x := Mux(dest(rb),ctx(1).addend.get(k),ctx(0).addend.get(k))
      }
      short.op.valid := valid && booking(2,0).orR
      short.op.bits := q
      val normal = short.out.toSeq.zip(Shoal.short) ++ (if(k<rounds) {
        val lane = Module(new CoveRound(rb+1)).io
        lane.in.valid := valid && booking(9)
        lane.in.bits := q
        Seq((lane.result,2))
      } else Seq.empty)
      if(k<4) normal else {
        val root = roots.get
        val pair = root.in(k-4)
        pair.valid := valid && booking(Delta.times(binary16).size-1,3).orR
        pair.bits := q
        val scalar = normal ++ root.scalar(k-4).toSeq.zip(Delta.scalarTimes(binary16))
        if(k==4) scalar ++ root.vector.toSeq.zip(Delta.vectorTimes(binary16)) else scalar
      }
    } else {
      val unit = Module(new ShoalElement(rb+1,k >= nf-2))
      val fp = unit.io
      fp.valid := valid
      fp.cancel := false.B
      fp.a := a.a
      fp.b := a.b
      fp.c := a.c
      fp.inst := a.inst
      fp.frm := a.frm
      fp.tag := a.tag
      fp.result.toSeq.zip(unit.delays).map { case (u,d) =>
        val v = Wire(Valid(new InletAnswer(rb+1)))
        v.valid := u.valid
        v.bits.tag := u.bits.tag
        v.bits.flags := u.bits.flags
        v.bits.data := u.bits.data
        (v,d)
      }
    }
    val responses = returns.map(_._1)
    assert(PopCount(responses.map(_.valid)) <= 1.U)
    val ret = Mux1H(responses.map(_.valid),responses.map(_.bits))
    for(t <- 0 until 2) {
      val preview = ctx(t).preview.get(k)
      val fire = returns.map { case (r,d) =>
        r.valid && !history(t)(d-2,0).orR && r.bits.tag(rb)===t.U
      }.reduce(_ || _)
      preview.bits.high.foreach(_ := ret.data(127,64))
      preview.valid := fire
      preview.bits.tag := ret.tag(rb-1,0)
      preview.bits.value := ret.data
      preview.bits.flags := ret.flags
      val out = ctx(t).result(nm+nd+k)
      out := preview
      out.valid := fire && !flush(t)
    }
  } else for(k <- 0 until nf) {
    val (valid,a) = send(lanes.map { j =>
      val n = if(j==0) 0.U else PopCount((0 until j).map(i => kind(i)(4)))
      kind(j)(4) && n===k.U
    })
    val fp = Module(new FmaPipe(rb+1))
    fp.io.valid := valid
    fp.io.cancel := false.B
    fp.io.a := a.a
    fp.io.b := a.b
    fp.io.c := a.c
    fp.io.inst := a.inst
    fp.io.frm := a.frm
    fp.io.tag := a.tag
    val out = fp.io.out
    deliver(nm+nd+k,out.valid,out.bits.tag,out.bits.data,out.bits.flags,fp.latency)
  }
}

// Two full-size, private Crest8 scheduling windows arbitrate into one
// physical core. Two primary fetches can share the two-block supply.
// A sole requester can take both. Enable is a reset-time population mask.
class Confluence(p: Summit, relay: Option[RelayPlan] = None, fold: Boolean = false,
                 grove: Option[GrovePlan] = None) extends Module {
  val direction = grove.map(_ => IO(Input(UInt(2.W))))
  val preferError = grove.filter(_.cairn).map(_ => IO(Input(Bool())))
  val trainingSlot = grove.filter(_.cairn).map(_ => IO(Output(Vec(2,UInt(p.width.dispatch.W)))))
  val observed = grove.map(_ => IO(Output(Vec(2,new GroveCount(p.width.dispatch)))))
  val translation = if(p.packing.exists(_.atlas)) Some(IO(Output(Vec(2,UInt(3.W))))) else None
  val mapped = if(p.packing.exists(_.atlas)) Some(IO(Output(Vec(2,Bool())))) else None
  val brook = p.packing.exists(_.brook)
  val hints = if(brook) Some(IO(Output(Vec(2,new BrookHint)))) else None
  val anticipate = if(brook) Some(IO(Input(UInt(2.W)))) else None
  val tide = p.packing.exists(_.disambiguate)
  val passUnknown = if(tide) Some(IO(Input(Bool()))) else None
  val disambiguation = if(tide) Some(IO(Output(Vec(2,new TideCount)))) else None
  val weave = p.packing.exists(_.weave)
  val combine = if(weave) Some(IO(Input(Bool()))) else None
  val compound = if(weave) Some(IO(Output(Vec(2,new WeaveCount(p.width.dispatch))))) else None
  val plan = p.packing.flatMap(_.delivery)
  val scan = plan.map(_.scan).getOrElse(p.width.dispatch)
  val delivery = plan.map(_ => IO(Output(new DecodeCounters)))
  val fpTransfers = p.packing.exists(_.fpTransfers)
  val fjord = if(fpTransfers) Some(IO(Output(Vec(2,new FjordCount(p.width.dispatch))))) else None
  val horizons = p.packing.flatMap(_.horizon).map(_ => IO(Vec(2,new HorizonPort)))
  val erase = if(fold) Some(IO(Input(UInt(2.W)))) else None
  val removed = if(fold) Some(IO(Output(Vec(2,new FoldStats)))) else None
  val policy = relay.map(_ => IO(Input(UInt(2.W))))
  val events = relay.map(_ => IO(Output(Vec(2,new RelayEvents))))
  val w = p.width.dispatch
  val harts = 0 until 2
  val advanceAcc = if(p.packing.exists(_.lateAcc)) Some(IO(Input(Bool()))) else None
  val limits = if(p.packing.exists(_.basin)) Some(IO(Input(new BasinCounts))) else None
  val usage = limits.map(_ => IO(Output(Vec(2,new BasinCounts))))
  val fastAcc = advanceAcc.map(_ => IO(Output(Vec(2,UInt(w.W)))))
  val packedReadback = if(p.packing.exists(_.inlet)) Some(IO(Output(Vec(2,Vec(w,UInt(128.W)))))) else None
  val packedIssue = if(p.packing.exists(_.inlet)) Some(IO(Output(Vec(2,UInt(w.W))))) else None
  val lanes = 0 until w
  val io = IO(new Bundle {
    val enable = Input(UInt(2.W))
    val recheck = Input(Bool())
    val deviceWord = Input(UInt(61.W))
    val time = Input(UInt(64.W))
    val pending = Input(Vec(2,UInt(12.W)))
    val serial = new MemoryPort
    val owner = Output(Bool())
    val fetch = Vec(2,new MemoryPort)
    val block = Vec(2,new FetchBlock(scan))
    val extra = Vec(2,new FetchBlock(scan))
    val data = Vec(2,Vec(w,new MemoryPort))
    val request = Output(Vec(2,Vec(w,new Probe)))
    val token = Output(Vec(2,Vec(w,UInt(50.W))))
    val committed = Output(Vec(2,Vec(w,new Retirement)))
    val stats = Output(Vec(2,new WindowStats(w,true)))
    val replay = Output(UInt(2.W))
    val trap = Output(Vec(2,new Trap))
    val pc = Output(Vec(2,UInt(64.W)))
    val phase = Output(Bool())
  })
  val controls = harts.map(t => withReset(reset.asBool || !io.enable(t)) {
    Module(new SummitHart(p,w,2))
  })
  val windows = harts.map(t => withReset(reset.asBool || !io.enable(t)) {
    Module(new PackedWindow(p,measured=true,pooled=true,relay=relay,fold=fold,grove=grove))
  })
  fjord.foreach(v => for(t <- harts) v(t) := windows(t).fjord.get)
  horizons.foreach(v => for(t <- harts) v(t) <> windows(t).horizon.get)
  val x = Module(new SharedExecution(p)).io
  val phase = RegInit(false.B)
  phase := !phase
  plan.foreach { cfg =>
    val pool = Module(new SharedDecode(cfg,w,grove.get,p.packing.exists(_.shoal),
      p.packing.exists(_.inlet),p.packing.exists(_.binary16),Cove.enabled(p),fpTransfers))
    pool.io.prefer := phase
    for(t <- harts) pool.io.port(t) <> windows(t).transport.get
    pool.io.precise.foreach { v =>
      for(t <- harts) v(t) := windows(t).singleInput.get
    }
    delivery.get := pool.io.stats
  }
  x.prefer := phase
  io.phase := phase
  x.recheck := io.recheck
  val slow = controls.map(_.io.mem)
  val want = harts.map(t => io.enable(t) && slow(t).valid)
  val prefer = RegInit(false.B)
  val held = RegInit(false.B)
  val last = Reg(Bool())
  val owner = Mux(held,last,want(1) && (prefer || !want(0)))
  val bus = io.serial
  io.owner := owner
  bus.valid := want.reduce(_ || _)
  bus.address := Mux(owner,slow(1).address,slow(0).address)
  bus.size := Mux(owner,slow(1).size,slow(0).size)
  bus.write := Mux(owner,slow(1).write,slow(0).write)
  bus.data := Mux(owner,slow(1).data,slow(0).data)
  held := bus.valid && !bus.ready
  last := owner
  when(bus.valid && bus.ready) { prefer := !owner }
  when(held) { assert(bus.valid && owner===last) }
  val engines = windows.map(_.io)
  io.replay := VecInit(windows.map(_.shared.get.rejected)).asUInt
  // Bound requests, including unsuccessful probes. Give the head prefix
  // priority over speculative probes. An ungranted operation retries in
  // its original window. No grant depends on a cache response.
  val ids = for(j <- lanes; t <- harts) yield (t,j)
  val previews = ids.map { case(t,j) => engines(t).preview(j) }
  val early = ids.map { case(t,j) => engines(t).stats.detail.get.probe(j) }
  val mask = VecInit(early).asUInt
  val granted = Wire(Vec(2*w,Bool()))
  for(writing <- Seq(false,true)) {
    val cap = if(writing) p.pipes.stores else p.pipes.loads
    val valid = VecInit(previews.map(a => a.valid && a.store===writing.B)).asUInt
    // Alternate partners within each rank. Keep the head of each
    // request class in front of the same hart's younger candidates.
    var todo = valid
    var winners = 0.U((2*w).W)
    for(i <- 0 until cap) {
      val retiring = todo & ~mask
      val live = Mux(retiring.orR,retiring,todo)
      val swap = phase ^ (i%2==1).B
      val preferred = live & Mux(swap,Fill(w,2.U(2.W)),Fill(w,1.U(2.W)))
      val sel = PriorityEncoderOH(Mux(preferred.orR,preferred,live))
      winners = winners | sel
      todo = todo & ~sel
    }
    if(!writing) granted := VecInit(winners.asBools)
    else {
      for(j <- previews.indices) { when(previews(j).store) { granted(j) := winners(j) } }
    }
  }
  val updates = Wire(Vec(2,Vec(2,Valid(UInt(61.W)))))
  for(t <- harts) {
    val ctrl = controls(t)
    val c = ctrl.io
    val e = engines(t)
    val ctx = windows(t).shared.get
    ctx <> x.ctx(t)
    advanceAcc.foreach { enable =>
      windows(t).advanceAcc.get := enable
      fastAcc.get(t) := windows(t).fastAcc.get
    }
    packedIssue.foreach(_(t) := VecInit(ctx.slot.map(a => a.kind(4) && (Inlet.arithmetic(a.inst) || (Cove.enabled(p).B && Cove.encoded(a.inst))))).asUInt)
    windows(t).policy.foreach(_ := policy.get)
    windows(t).events.foreach(e => events.get(t) := e)
    windows(t).erase.foreach(_ := erase.get)
    windows(t).removed.foreach(e => removed.get(t) := e)
    windows(t).anticipate.foreach(_ := anticipate.get)
    windows(t).hint.foreach(h => hints.get(t) := h)
    windows(t).passUnknown.foreach(_ := passUnknown.get)
    windows(t).disambiguation.foreach(e => disambiguation.get(t) := e)
    windows(t).combine.foreach(_ := combine.get)
    windows(t).compound.foreach(e => compound.get(t) := e)
    windows(t).capacity.foreach(_ := limits.get)
    windows(t).usage.foreach(c => usage.get(t) := c)
    windows(t).direction.foreach(_ := direction.get)
    windows(t).preferError.foreach(_ := preferError.get)
    windows(t).trainingSlot.foreach(e => trainingSlot.get(t) := e)
    windows(t).observed.foreach(e => observed.get(t) := e)
    e.h <> ctrl.window.get
    translation.foreach(_(t) := Cat(c.walking,c.startWalk.get,c.secondHit.get))
    mapped.foreach(_(t) := e.h.pages.get.translated && e.h.hold)
    x.serial(t) := c.retire.valid
    e.enable := io.enable(t)
    e.deviceWord.get := io.deviceWord
    c.resetPc := "h1000".U
    c.pending := io.pending(t)
    c.hart := t.U
    c.time := io.time
    c.snoop := 0.U.asTypeOf(c.snoop)
    for(k <- 0 until 2) {
      val lastBeat = RegNext(updates(t)(k),0.U.asTypeOf(updates(t)(k)))
      x.updates(t)(k) := lastBeat
      ctrl.invalidate.get(k).valid := x.updates(1-t)(k).valid
      ctrl.invalidate.get(k).bits := Cat(x.updates(1-t)(k).bits,0.U(3.W))
    }
    c.mem.ready := owner===t.U && bus.ready && want(t)
    c.mem.read := bus.read
    c.mem.error := bus.error
    io.fetch(t) <> c.fetch
    io.fetch(t).valid := c.fetch.valid && io.enable(t)
    c.fetch.ready := io.fetch(t).ready && io.enable(t)
    io.block(t) <> e.fetch
    val more = e.extra.get
    val spare = !engines(1-t).fetch.valid
    io.extra(t) <> more
    io.extra(t).valid := more.valid && spare
    more.ready := io.extra(t).ready && spare
    io.pc(t) := c.pc
    io.trap(t) := c.trap
    io.stats(t) := e.stats
    io.token(t) := e.demand.get
    assert(!c.fetch.valid || !e.fetch.valid)
    assert(!(c.retire.valid || c.trap.valid || c.mem.valid) || !e.h.commit.map(_.valid).reduce(_ || _))
    for(j <- lanes) {
      val a = io.data(t)(j)
      val u = e.data(j)
      val allow = !bus.valid && granted(2*j+t)
      a <> u
      io.request(t)(j) := e.preview(j)
      io.request(t)(j).valid := allow && e.preview(j).valid
      a.valid := allow && u.valid
      u.ready := allow && a.ready
      packedReadback.foreach { v =>
        val port = e.h.vectors.get
        v(t)(j) := Mux(c.retire.valid,port.loaded,port.data(j))
      }
      io.committed(t)(j) := (if(j==0) Mux(c.retire.valid,c.retire,e.h.commit(j)) else e.h.commit(j))
      when(a.valid && a.ready && a.write) { assert(e.h.commit(j).valid === !a.error) }
    }
    val publish = VecInit(io.data(t).map(a => a.valid && a.write && a.ready && !a.error)).asUInt
    val serialWrite = c.mem.valid && c.mem.ready && !c.mem.error && c.mem.write
    var rest = publish
    for(k <- 0 until 2) {
      val sel = PriorityEncoderOH(rest)
      updates(t)(k).valid := sel.orR || (serialWrite && (k==0).B)
      updates(t)(k).bits := Mux(serialWrite,c.mem.address(63,3),
        Mux1H(sel.asBools,io.data(t).map(_.address(63,3))))
      rest = rest & ~sel
    }
    assert(!rest.orR && !(serialWrite && publish.orR))
  }
  assert(PopCount(io.committed.flatMap(_.map(_.valid))) <= w.U)
  assert(PopCount(Cat(io.stats.map(_.dispatch))) <= w.U)
  assert(!(io.stats(0).issue & io.stats(1).issue).orR)
}
