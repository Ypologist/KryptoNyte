// Licensed under the Solderpad Hardware License v 2.1
package scabook.riscv

import chisel3._
import chisel3.util._

class PipeRequest(tagBits: Int) extends Bundle {
  val tag = UInt(tagBits.W)
  val a = UInt(64.W)
  val b = UInt(64.W)
  val func = UInt(3.W)
  val word = Bool()
}

// Single admission per M path. Products need no shared writeback slot
// with the iterative divider, so they can issue while a quotient is pending.
class ComplexPipe(tagBits: Int) extends Module {
  val io = IO(new Bundle {
    val start = Flipped(Valid(new PipeRequest(tagBits)))
    val flush = Input(Bool())
    val dividing = Output(Bool())
    val result = Output(Vec(2,Valid(new Bundle {
      val tag = UInt(tagBits.W)
      val value = UInt(64.W)
    })))
  })
  val prod = Module(new ProductLane(tagBits)).io
  val div = Module(new QuotientLane).io
  val req = io.start.bits
  prod.valid := io.start.valid && !req.func(2)
  prod.kill := io.flush
  prod.a := req.a
  prod.b := req.b
  prod.narrow := req.word
  prod.tag := req.tag
  prod.func := req.func(1,0)
  div.start := io.start.valid && req.func(2)
  div.kill := io.flush
  div.a := req.a
  div.b := req.b
  div.narrow := req.word
  div.rem := req.func(1)
  div.unsigned := req.func(0)
  io.dividing := div.busy
  io.result(0).valid := prod.out.valid
  io.result(0).bits.tag := prod.dest
  io.result(0).bits.value := prod.out.bits
  io.result(1).valid := div.out.valid
  io.result(1).bits.tag := RegEnable(req.tag,div.start)
  io.result(1).bits.value := div.out.bits
}

class Wake(tagBits: Int) extends Bundle {
  val mapped = Bool()
  val tag = UInt(tagBits.W)
}
class Pending(tagBits: Int) extends Bundle {
  val op = new Decoded
  val tag = UInt(tagBits.W)
  val a = new Wake(tagBits)
  val b = new Wake(tagBits)
  val c = new Wake(tagBits)
}

class PackedStats(w: Int) extends Bundle {
  val probe = UInt(w.W)
  val loads = UInt(w.W)
  val forwarded = UInt(w.W)
  val retry = UInt(w.W)
  val links = UInt(w.W)
  val queued = UInt(16.W)
  val waiting = UInt(16.W)
  val ready = UInt(16.W)
  val head = UInt(4.W)
  val supply = UInt(8.W)
  val credit = UInt(8.W)
  val stores = UInt(8.W)
}
class WindowStats(w: Int, packed: Boolean = false) extends Bundle {
  val detail = if(packed) Some(new PackedStats(w)) else None
  val running = Bool()
  val dispatch = UInt(w.W)
  val issue = UInt(w.W)
  val floating = UInt(w.W)
  val multiply = UInt(w.W)
  val branches = UInt(w.W)
  val paired = Bool()
  val checked = Bool()
  val discard = Bool()
  val learned = Bool()
  val blocked = UInt(w.W)
  val robFull = Bool()
  val iqFull = Bool()
  val lsqFull = Bool()
  val checkpoints = UInt(16.W)
  val rows = UInt(16.W)
  val redirect = Bool()
  val precise = Bool()
  val wrap = Bool()
  val memory = Bool()
  val starvation = Bool()
}

class WindowIO(p: Summit, measured: Boolean = false) extends Bundle {
  private val w = p.width.dispatch / p.threads
  val h = Flipped(new WindowLink(w,p.packing.exists(_.atlas),p.packing.exists(_.inlet)))
  private val scan = p.packing.flatMap(_.delivery).map(_.scan).getOrElse(w)
  val fetch = new FetchBlock(scan)
  val deviceWord = if(p.packing.nonEmpty) Some(Input(UInt(61.W))) else None
  val extra = if(p.packing.exists(_.second)) Some(new FetchBlock(scan)) else None
  val data = Vec(w,new MemoryPort)
  val preview = Output(Vec(w,new Probe))
  // Observation only. ID survives retries and changes whenever the ROB slot is reused.
  val demand = if(measured) Some(Output(Vec(w,UInt(50.W)))) else None
  val enable = Input(Bool())
  val stats = Output(new WindowStats(w,p.packing.nonEmpty))
}

// One spatial slice. Each source names either a prior version in the physical
// result file or the architectural register. A retired producer is read from
// committed state until its consumer executes. A still-live consumer prevents
// any younger writer from retiring, including after the producer row is reused.
class Window(p: Summit) extends Module {
  val io = IO(new WindowIO(p))
  val w = p.width.dispatch / p.threads
  val width = p.width
  val ways = p.threads
  val np = p.pipes.complex / ways
  val nf = p.pipes.floating / ways
  require(!p.fastFp || (nf >= 1 && nf <= w))
  val nb = p.pipes.branch / ways
  val nl = p.pipes.loads / ways
  val ns = p.pipes.addresses.min(p.pipes.stores) / ways
  val rowCount = p.perHart / w
  val rb = log2Ceil(rowCount)
  val lb = log2Ceil(w)
  val tb = rb + lb
  val quota = p.iq / ways / w
  val maxEntries = p.lsq / ways
  val physRows = (p.prf / ways - 32) / w
  val depth = rowCount.min(physRows)
  val initial = Seq(width.fetch,width.decode,width.rename,width.dispatch).min / ways
  val issueLimit = width.issue.min(p.pipes.simple+p.pipes.complex) / ways
  val commitLimit = width.retire / ways
  require(isPow2(w) && w >= 2 && p.perHart % w == 0 && rowCount >= 2 && depth > 0)
  require(Seq(np,nb,nl,ns,initial,issueLimit,commitLimit,quota).min > 0)
  require(np <= w && nb <= w && maxEntries >= w && p.checkpoints >= w)
  require(p.iq % (ways*w) == 0)
  val h = io.h
  val stat = io.stats
  val active = RegInit(false.B)
  val precise = RegInit(false.B)
  val start = h.offer && !active && !precise && io.enable
  val abort = active && (h.interrupt || !io.enable)
  val front = Module(new BlockSupply(p,w)).io
  front.fs := h.fs
  front.frm := h.frm
  io.fetch <> front.fetch
  val head = RegInit(0.U(rb.W))
  val tail = RegInit(0.U(rb.W))
  val rows = RegInit(0.U(log2Ceil(rowCount+1).W))
  val branches = RegInit(0.U(log2Ceil(p.checkpoints+1).W))
  val memories = RegInit(0.U(log2Ceil(maxEntries+1).W))
  val rat = Reg(Vec(if(p.fastFp) 64 else 32,new Wake(tb)))
  def name(d: Decoded): UInt = if(p.fastFp) Cat(d.floating,d.rd) else d.rd
  def fp(d: Decoded): Bool = if(p.fastFp) d.floating else false.B
  val live = RegInit(VecInit(Seq.fill(w)(0.U(rowCount.W))))
  val complete = RegInit(VecInit(Seq.fill(w)(0.U(rowCount.W))))
  val bypass = RegInit(VecInit(Seq.fill(w)(0.U(rowCount.W))))
  val inst = Seq.fill(w)(Mem(rowCount,new Decoded))
  val values = Seq.fill(w)(Mem(rowCount,UInt(64.W)))
  val addresses = Seq.fill(w)(Mem(rowCount,UInt(64.W)))
  val nextPc = Seq.fill(w)(Mem(rowCount,UInt(64.W)))
  val aq = Seq.fill(w)(Module(new Queue(new Pending(tb),quota,hasFlush=true)).io)
  val m = Seq.fill(np)(Module(new ComplexPipe(tb)).io)
  val floating = Seq.fill(if(p.fastFp) nf else 0)(Module(new FmaPipe(tb)).io)
  val flags = Seq.fill(w)(Mem(rowCount,UInt(5.W)))
  val issued = Wire(Vec(w,Bool()))
  val pop = Wire(Vec(w,Bool()))
  val alloc = Wire(Vec(w,Bool()))
  val miss = Wire(Vec(w,Bool()))
  val replay = Wire(Vec(w,Bool()))
  val flush = Wire(Bool())
  val mask = VecInit(live.map(_(head)))
  val work = front.out.bits
  val branchRet = Wire(Vec(w,Bool()))
  val memRet = Wire(Vec(w,Bool()))
  val loadRet = Wire(Vec(w,Bool()))
  val storeRet = Wire(Vec(w,Bool()))
  val train = Wire(Vec(w,Valid(new Training)))
  val retiring = VecInit(inst.map(_(head)))
  val free = rows < depth.U
  val headOH = UIntToOH(head,rowCount)
  val tailOH = UIntToOH(tail,rowCount)
  val iqRoom = aq.indices.map(j => !work.mask(j) || aq(j).enq.ready).reduce(_ && _)
  val allocBr = PopCount(work.inst.zipWithIndex.map { case (d,j) => work.mask(j) && d.control })
  val allocMem = PopCount(work.inst.zipWithIndex.map { case (d,j) => work.mask(j) && (d.load || d.store) })
  val room = (branches +& allocBr) <= p.checkpoints.U && (memories +& allocMem) <= maxEntries.U
  front.out.ready := active && !flush && free && iqRoom && room
  val push = front.out.fire && work.mask.orR
  def tag(r: UInt,j: Int): UInt = Cat(r,j.U(lb.W))
  def row(id: UInt): UInt = id(tb-1,lb)
  def lane(id: UInt): UInt = id(lb-1,0)
  def age(r: UInt): UInt = Ring.distance(head,r,rowCount)
  def countBefore(bits: Vec[Bool],j: Int): UInt =
    if (j == 0) 0.U else PopCount(bits.take(j))
  val pA = Wire(Vec(w,UInt(64.W)))
  val pC = Wire(Vec(w,UInt(64.W)))
  val pB = Wire(Vec(w,UInt(64.W)))
  val waiting = Wire(Vec(w,Bool()))
  val grants = Wire(Vec(w,Bool()))
  val available = Wire(Vec(w,Bool()))
  val requests = aq.map(_.deq.bits)
  // A row holds a checkpoint until all earlier instructions have retired.
  // Only committed register contents survive a correction. Unissued entries
  // and late M results are invalidated on the same edge as the redirect.
  for (j <- 0 until w) {
    val q = aq(j)
    val d = work.inst(j)
    alloc(j) := push && work.mask(j)
    q.flush.get := flush
    q.enq.valid := alloc(j)
    q.enq.bits.op := d
    q.enq.bits.tag := tag(tail,j)
    def rename(r: UInt): Wake = {
      val s = WireDefault(rat(r))
      for (k <- 0 until j) {
        when(name(work.inst(k)) === r && r.orR) {
          s.mapped := true.B
          s.tag := tag(tail,k)
        }
      }
      s
    }
    // f0 is a writable architectural register. Its RAT index is 32.
    def sources(u: Decoded): (UInt,UInt,UInt) = if(p.fastFp) (
      Cat(u.floating,u.r1),Cat(u.floating,Mux(u.floating,u.inst(24,20),u.r2)),
      Mux(u.fusion,Cat(true.B,u.inst(31,27)),0.U(6.W))) else (u.r1,u.r2,0.U(5.W))
    val (n1,n2,n3) = sources(d)
    q.enq.bits.a := rename(n1)
    q.enq.bits.b := rename(n2)
    q.enq.bits.c := rename(n3)
    when(alloc(j)) { inst(j)(tail) := d }
    val req = requests(j)
    def read(src: Wake, r: UInt): (Bool,UInt) = {
      val k = lane(src.tag)
      val id = row(src.tag)
      val before = age(id) < age(row(req.tag)) || (id === row(req.tag) && k < j.U)
      val renamed = src.mapped && before && live(k)(id)
      val data = VecInit(values.map(_(id)))(k)
      val base = if(p.fastFp) Mux(r(5),h.f(r(4,0)),h.x(r(4,0))) else h.x(r)
      (!renamed || bypass(k)(id), Mux(renamed,data,base))
    }
    val (r1,r2,r3) = sources(req.op)
    val (av,a) = read(req.a,r1)
    val (bv,b) = read(req.b,r2)
    val (cv,c) = if(p.fastFp) read(req.c,r3) else (true.B,0.U(64.W))
    pC(j) := c
    pA(j) := a
    pB(j) := b
    waiting(j) := q.deq.valid && !(av && bv && cv)
    available(j) := q.deq.valid && av && bv && cv &&
      !(req.op.complex && req.op.func(2) && m(j%np).dividing)
  }
  // One age-arbitrated request per execution group. Integer operations can
  // use the simple logic on M lanes when no multicycle request is selected.
  def earlier(k: Int,j: Int): Bool = {
    val a = age(row(requests(k).tag))
    val b = age(row(requests(j).tag))
    a < b || (a === b && (k<j).B)
  }
  val qReady = Wire(Vec(w,Bool()))
  for (j <- 0 until w) {
    val me = requests(j).op
    val occupied = (0 until w).filter(_ != j).map { k =>
      val other = requests(k).op
      val sameFp = if(p.fastFp && k%nf == j%nf) fp(me) && fp(other) else false.B
      val clash = sameFp || ((k%np==j%np).B && me.complex && other.complex) ||
        ((k%nb==j%nb).B && me.control && other.control)
      available(k) && clash && earlier(k,j)
    }.reduce(_ || _)
    grants(j) := available(j) && !occupied
    val older = if (issueLimit>=w) false.B else
      PopCount((0 until w).map(k => grants(k) && earlier(k,j))) >= issueLimit.U
    qReady(j) := grants(j) && !older
    issued(j) := qReady(j) && active && !abort
    aq(j).deq.ready := issued(j)
  }
  for (k <- floating.indices) {
    val group = k until w by nf
    val select = group.map(j => issued(j) && fp(requests(j).op))
    val f = floating(k)
    assert(PopCount(select) <= 1.U)
    def pick(g: Int => UInt) = Mux1H(select,group.map(g))
    f.valid := select.reduce(_ || _)
    f.cancel := flush
    f.a := pick(pA(_))
    f.b := pick(pB(_))
    f.c := pick(pC(_))
    f.inst := pick(j => requests(j).op.inst)
    f.tag := pick(j => requests(j).tag)
    f.frm := h.frm
  }
  for (k <- m.indices) {
    val group = (k until w by np)
    val selects = group.map(j => issued(j) && requests(j).op.complex)
    val port = m(k)
    port.flush := flush
    port.start.valid := selects.reduce(_ || _)
    assert(PopCount(selects) <= 1.U)
    def pick(f: Int => UInt) = Mux1H(selects,group.map(f))
    port.start.bits.a := pick(pA(_))
    port.start.bits.b := pick(pB(_))
    port.start.bits.tag := pick(j => requests(j).tag)
    port.start.bits.func := pick(j => requests(j).op.func)
    port.start.bits.word := pick(j => requests(j).op.inst(3).asUInt)
  }
  for (j <- 0 until w) {
    val req = requests(j)
    val d = req.op
    val alu = Module(new IntegerLane).io
    val r = row(req.tag)
    val simple = issued(j) && !d.complex && !fp(d)
    alu.i := d.inst
    alu.a := pA(j)
    alu.b := pB(j)
    alu.pc := d.pc
    alu.fall := X.next(d.pc,d.raw)
    when(issued(j)) {
      assert(live(j)(r))
      nextPc(j)(r) := Mux(fp(d),alu.fall,alu.target)
      addresses(j)(r) := pA(j) + Mux(d.store,X.immS(d.inst),X.immI(d.inst))
    }
    when(simple) {
      assert(alu.legal || d.store || d.load)
      values(j)(r) := Mux(d.store,pB(j),alu.value)
    }
    val fpDone = if (p.fastFp) {
      val out = floating(j%nf).out
      val select = out.valid && lane(out.bits.tag) === j.U
      val index = row(out.bits.tag)
      when(select) {
        assert(live(j)(index))
        values(j)(index) := out.bits.data
        flags(j)(index) := out.bits.flags
      }
      Mux(select,UIntToOH(index,rowCount),0.U)
    } else 0.U
    val extra = fpDone | m(j%np).result.map { out =>
      val select = out.valid && lane(out.bits.tag) === j.U
      val index = row(out.bits.tag)
      when(select) {
        assert(live(j)(index))
        values(j)(index) := out.bits.value
      }
      Mux(select,UIntToOH(index,rowCount),0.U)
    }.reduce(_ | _)
    val clear = Mux(pop(j),headOH,0.U)
    val done = Mux(simple,UIntToOH(r,rowCount),0.U)
    live(j) := (live(j) & ~clear) | Mux(alloc(j),tailOH,0.U)
    complete(j) := (complete(j) & ~clear) | done | extra
    bypass(j) := (bypass(j) & ~clear) | Mux(d.load,0.U,done) | extra
    when(flush) { live(j) := 0.U; complete(j) := 0.U; bypass(j) := 0.U }
  }
  // The unretired suffix of the oldest row is the precise checkpoint.
  // Access in program order. Older same-bank requests get the grant. A
  // conflicting store forces a new edge before a younger load can read.
  var prefix: Bool = active && !abort
  var resume: UInt = h.pc
  val bankConflict = Wire(Vec(w,Bool()))
  // If position j can retire, *every* earlier live position has
  // retired on this edge. Thus rank and resource use for j can be
  // computed from live metadata before any response or permission check.
  // In particular this identity cannot authorize a store by itself.
  val prevLoad = VecInit(retiring.zipWithIndex.map { case (d,j) => mask(j) && d.load })
  val prevStore = VecInit(retiring.zipWithIndex.map { case (d,j) => mask(j) && d.store })
  val pass = Wire(Vec(w,Bool()))
  val parallel = p.stages.parallelPrefix
  for (j <- 0 until w) {
    val pc = nextPc(j)(head)
    val d = retiring(j)
    val v = values(j)(head)
    val addr = addresses(j)(head)
    val port = io.data(j)
    val c = h.commit(j)
    val mem = d.load || d.store
    val size = d.func(1,0)
    val legal = addr(63,28) === 8.U && !(addr(2,0) & VecInit(0.U,1.U,3.U,7.U)(size)).orR
    val olderOk = if(parallel) active && !abort &&
      pass.take(j).foldLeft(true.B)(_ && _) else prefix
    val rank = countBefore(if(parallel) mask else pop,j)
    val within = rank < commitLimit.U
    val can = olderOk && mask(j) && complete(j)(head) && within
    val conflict = if (p.l1d.ports == 2 && j > 0) {
      val older = (0 until j).map { k =>
        val same = ((io.data(k).address >> 3) & (p.l1d.banks-1).U) ===
          ((addr >> 3) & (p.l1d.banks-1).U)
        val load = if (parallel) prevLoad(k) else loadRet(k)
        val store = if (parallel) prevStore(k) else storeRet(k)
        (same && load, store && (same || d.load))
      }
      val reads = PopCount(older.map(_._1))
      older.map(_._2).reduce(_ || _) || Mux(d.load,reads >= 2.U,reads.orR)
    } else (0 until j).map { k =>
      val other = io.data(k)
      val matchBank = ((other.address >> 3) & (p.l1d.banks-1).U) ===
        ((addr >> 3) & (p.l1d.banks-1).U)
      if(parallel) (prevLoad(k) || prevStore(k)) && (matchBank || (prevStore(k) && d.load))
      else memRet(k) && (matchBank || (other.write && d.load))
    }.foldLeft(false.B)(_ || _)
    val capacity = Mux(d.store,countBefore(if(parallel) prevStore else storeRet,j)<ns.U,
      countBefore(if(parallel) prevLoad else loadRet,j)<nl.U)
    bankConflict(j) := can && mem && (conflict || !capacity)
    // The cache may read ordinary DRAM speculatively, but all externally
    // visible stores and actual load consumption still require the prefix.
    io.preview(j).valid := active && !abort && mask(j) && complete(j)(head) && mem && legal
    io.preview(j).addr := addr
    io.preview(j).store := d.store
    io.preview(j).size := size
    io.preview(j).data := v
    port.valid := can && mem && legal && capacity && !conflict
    port.address := addr
    port.size := size
    port.data := v
    port.write := d.store && port.valid
    val served = !mem || (legal && capacity && !conflict && port.ready && !port.error)
    pass(j) := !mask(j) || (within && complete(j)(head) && served &&
      !(d.control && pc =/= d.prediction))
    val access = port.valid && port.ready
    val bad = (mem && !legal) || (access && port.error)
    pop(j) := can && !bad && (!mem || access)
    replay(j) := can && bad
    miss(j) := pop(j) && d.control && pc =/= d.prediction
    branchRet(j) := pop(j) && d.control
    loadRet(j) := pop(j) && d.load
    storeRet(j) := pop(j) && d.store
    memRet(j) := loadRet(j) || storeRet(j)
    if(!parallel) { prefix = prefix && (!mask(j) || (pop(j) && !miss(j))) }
    val raw = port.read
    val load = MuxLookup(d.func,raw)(Seq(
      0.U -> X.sx(raw(7,0)), 1.U -> X.sx(raw(15,0)), 2.U -> X.word(raw),
      4.U -> raw(7,0), 5.U -> raw(15,0), 6.U -> raw(31,0)))
    c.valid := pop(j)
    c.rd := d.rd
    c.pc := d.pc
    c.insn := d.raw
    c.fp := fp(d)
    c.data := Mux(!fp(d) && !d.rd.orR,0.U,Mux(d.load,load,v))
    c.flags := Mux(fp(d),flags(j)(head),0.U)
    c.mode := h.mode
    train(j).valid := branchRet(j) && d.op =/= 111.U
    train(j).bits.pc := d.pc
    train(j).bits.next := pc
    train(j).bits.taken := pc =/= X.next(d.pc,d.raw)
    train(j).bits.jalr := d.op === 103.U
    when(pop(j)) { assert(d.pc === resume) }
    resume = Mux(pop(j),pc,resume)
  }
  val popRow = rows.orR && mask.asUInt === pop.asUInt
  val correct = miss.asUInt.orR
  val retry = replay.asUInt.orR
  val drain = active && front.empty && !rows.orR
  val stop = abort || retry || drain
  flush := correct || stop || start
  front.start.valid := start || correct
  front.start.bits := Mux(start,h.pc,resume)
  front.cancel := stop
  val update = train.map(_.valid).reduce(_ || _)
  val sample = PriorityMux(train.map(e => e.valid -> e.bits))
  if(p.stages.trainNext) {
    // Only a retired branch can train, even if a younger branch redirects.
    front.train.valid := RegNext(update,false.B)
    front.train.bits := RegEnable(sample,update)
  } else {
    front.train.valid := update
    front.train.bits := sample
  }
  h.resume := resume
  h.hold := active || start
  // Release for *one* precise instruction after fetch stops, so unsupported
  // instructions, faults and MMIO cannot loop through speculative admission.
  when(stop && !abort) { precise := true.B }
  when(!io.enable || !h.offer || h.interrupt) { precise := false.B }
  when(start) { active := true.B }
  when(stop) { active := false.B }
  when(push) { tail := Ring.add(tail,1.U,rowCount) }
  when(popRow) { head := Ring.add(head,1.U,rowCount) }
  rows := rows + push.asUInt - popRow.asUInt
  branches := branches + Mux(push,allocBr,0.U) - PopCount(branchRet)
  memories := memories + Mux(push,allocMem,0.U) - PopCount(memRet)
  for (j <- 0 until w) {
    val rd = name(retiring(j))
    when(pop(j) && rd.orR && rat(rd).tag === tag(head,j)) { rat(rd).mapped := false.B }
  }
  for (j <- 0 until w) {
    val rd = name(work.inst(j))
    when(alloc(j) && rd.orR) {
      rat(rd).mapped := true.B
      rat(rd).tag := tag(tail,j)
    }
  }
  when(flush) {
    head := 0.U
    tail := 0.U
    rows := 0.U
    branches := 0.U
    memories := 0.U
    for (r <- rat) { r.mapped := false.B }
  }
  stat.running := active
  stat.checked := front.checked
  stat.discard := front.discard
  stat.learned := front.learned
  stat.dispatch := alloc.asUInt
  stat.issue := issued.asUInt
  stat.floating := VecInit(requests.zipWithIndex.map { case (r,j) =>
    issued(j) && fp(r.op)
  }).asUInt
  stat.multiply := VecInit(requests.zipWithIndex.map { case (r,j) =>
    issued(j) && r.op.complex && !r.op.func(2)
  }).asUInt
  stat.paired := p.stages.localPair.B && push && PopCount(
    work.inst.zipWithIndex.map { case (d,j) =>
      work.mask(j) && d.control && d.prediction =/= X.next(d.pc,d.raw)
    }) >= 2.U
  stat.branches := VecInit(requests.zipWithIndex.map { case (r,j) =>
    issued(j) && r.op.control
  }).asUInt
  stat.blocked := waiting.asUInt
  stat.robFull := !free && active
  stat.iqFull := active && front.out.valid && !iqRoom
  stat.lsqFull := active && front.out.valid && (memories +& allocMem)>maxEntries.U
  stat.checkpoints := branches
  stat.rows := rows
  stat.redirect := correct
  stat.precise := retry || drain
  stat.wrap := push && tail === (rowCount-1).U
  stat.memory := bankConflict.asUInt.orR
  stat.starvation := active && !front.out.valid
  assert(rows <= depth.U && head < rowCount.U && tail < rowCount.U)
  assert(memories <= maxEntries.U && branches <= p.checkpoints.U)
  assert(!rows.orR || mask.asUInt.orR)
  assert(!active || !rat(0).mapped)
  assert(PopCount(branchRet) <= branches)
  assert(PopCount(memRet) <= memories)
}
