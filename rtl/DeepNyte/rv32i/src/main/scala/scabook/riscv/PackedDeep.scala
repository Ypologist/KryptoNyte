// Licensed under the Solderpad Hardware License v 2.1
package scabook.riscv

import chisel3._
import chisel3.util._

/** Four-wide, one architectural thread. Unlike DeepWindow's row experiments,
  * retirement and allocation use instruction credits. A physical index is
  * never reused until its old instruction has retired or been annulled.
  */
case class PackedConfig(entries: Int = 64, pooled: Boolean = false,
                        loadGap: Int = 5, continueStore: Boolean = false,
                        stores: Int = 8, pace: Boolean = false,
                        registerCut: Boolean = false, stageWrites: Boolean = false,
                        localSelect: Boolean = false, aheadRead: Boolean = false,
                        pattern: Boolean = false, refillDispatch: Boolean = false,
                        linkLogic: Boolean = false, registeredRead: Boolean = false,
                        striped: Boolean = false, parallelRank: Boolean = false,
                        prefixRank: Boolean = false, secondBlock: Boolean = false,
                        cascade: Boolean = false) {
  require(!cascade || (secondBlock && !registeredRead && !striped))
  require(!secondBlock || (refillDispatch && pattern && linkLogic && entries == 64))
  require(Set(64, 128).contains(entries))
  require(loadGap >= 2 && loadGap <= 5)
  require(Set(8, 16, 32).contains(stores))
  require(!localSelect || (registerCut && stageWrites && pace && !pooled))
  require(!prefixRank || (registeredRead && linkLogic && !striped && entries == 64))
  require(!parallelRank || striped)
  require(!striped || (registeredRead && linkLogic && entries == 64))
  require(!registeredRead || (aheadRead && stageWrites))
  require(!linkLogic || (aheadRead && pooled))
  require(!refillDispatch || registerCut)
  require(!aheadRead || (pace && registerCut && loadGap == 2 && !localSelect))
  val phys = entries + 32 + 16
  val tag = log2Ceil(phys)
  val index = log2Ceil(entries)
  val ticket = log2Ceil(stores) + 1
}

class PredictedWord extends Bundle {
  val pc = UInt(32.W)
  val word = new FetchWord
  val next = UInt(32.W)
  val ras = Bool()
}

class PackedSlot(c: PackedConfig) extends Bundle {
  val fetch = new PredictedWord
  val a = UInt(c.tag.W)
  val b = UInt(c.tag.W)
  val dst = UInt(c.tag.W)
  val old = UInt(c.tag.W)
  val rd = UInt(5.W)
  val ticket = UInt(c.ticket.W)
  def inst: UInt = fetch.word.inst
  def store: Bool = inst(6,0) === RiscvOpcodes.STORE
}

class PackedRead extends Bundle {
  val valid = Output(Bool())
  val addr = Output(UInt(32.W))
  val ready = Input(Bool())
  val data = Input(UInt(32.W))
  val error = Input(Bool())
}

class PackedDeep(val c: PackedConfig) extends Module {
  override def desiredName = "RiscvSpeculative"
  val io = IO(new CoreIO(4))
  // The predicted successor is a second independent read of instruction
  // memory. No response may steer, train or allocate until its PC matches.
  val fetch2Pc = if (c.secondBlock) Some(IO(Output(word()))) else None
  val fetch2 = if (c.secondBlock) Some(IO(Input(Vec(4, new FetchWord)))) else None
  val permitPrivate = Some(IO(Input(Bool())))
  val privateRead = Some(IO(Output(Bool())))
  val load2 = Some(IO(new PackedRead))
  val events = IO(Output(new Events(DeepWindow.stack.copy(entries = c.entries))))
  events := 0.U.asTypeOf(events)
  val lanes = 0 until 4
  val n = c.entries
  val slots = 0 until n
  def bits(xs: Seq[Bool]) = VecInit(xs).asUInt
  def idx() = UInt(c.index.W)
  def tag() = UInt(c.tag.W)
  def word() = UInt(32.W)
  def mask() = UInt(n.W)
  def oh(k: UInt, enable: Bool): UInt = Mux(enable, UIntToOH(k, n), 0.U(n.W))
  def union(xs: Seq[UInt]) = xs.reduce(_ | _)
  def first(m: UInt, start: UInt): UInt = {
    val upper = m & ~(UIntToOH(start, n) - 1.U)
    PriorityEncoderOH(Mux(upper.orR, upper, m))
  }

  val halted = RegInit(false.B)
  val trap = RegInit(0.U.asTypeOf(new Trap))
  io.halted := halted
  io.trap := trap
  val head = RegInit(0.U(c.index.W))
  val tail = RegInit(0.U(c.index.W))
  val used = RegInit(0.U((c.index + 1).W))
  def age(k: UInt): UInt = k - head
  val entries = Reg(Vec(n, new PackedSlot(c)))
  val pending = RegInit(0.U(n.W))
  val done = RegInit(0.U(n.W))
  val saved = RegInit(0.U(n.W))
  val result = Mem(n, new Result)
  val prf = Mem(c.phys, word())
  val ready = RegInit(Fill(c.phys, true.B))
  val initialized = RegInit(0.U(c.phys.W))
  // A staged writer has exactly one owner per physical name. Its
  // registered data are visible to both the next ALU and retirement
  // while the multi-port PRF accepts the previous cycle's outputs.
  class WritePort extends Bundle {
    val valid = Bool()
    val dest = tag()
    val data = word()
  }
  val staged = if (c.stageWrites) Some(RegInit(0.U.asTypeOf(Vec(11, new WritePort)))) else None
  def read(t: UInt): UInt = {
    val file = Mux(initialized(t) && t.orR, prf(t), 0.U)
    staged.map { ports =>
      val hits = ports.map(w => w.valid && w.dest === t)
      Mux(hits.reduce(_ || _), Mux1H(hits, ports.map(_.data)), file)
    }.getOrElse(file)
  }
  // Flight may grant a consumer while its producer is calculating
  // an address. It must not execute until the read is locally validated.
  val returns = if (c.aheadRead) Some(Wire(Vec(2, new WritePort))) else None
  def operand(t: UInt): UInt = returns.map { ports =>
    val hits = ports.map(w => w.valid && w.dest === t)
    Mux(hits.reduce(_ || _), Mux1H(hits, ports.map(_.data)), read(t))
  }.getOrElse(read(t))
  val writeReady = collection.mutable.ArrayBuffer.empty[UInt]
  def wake(t: UInt, fire: Bool): Unit =
    writeReady += Mux(fire, UIntToOH(t, c.phys), 0.U(c.phys.W))
  private var portNumber = 0
  def write(t: UInt, data: UInt, fire: Bool): Unit = {
    staged match {
      case Some(out) =>
        val w = out(portNumber)
        w.valid := fire
        w.dest := t
        w.data := data
        when(w.valid) { prf(w.dest) := w.data }
      case None => when(fire) { prf(t) := data }
    }
    portNumber += 1
  }

  // Every instruction takes one name, including non-writers. A non-writer
  // returns that same name. This makes rollback of the free ring identical
  // to rollback of the ROB tail. A four-deep recycler on each bank isolates
  // reclamation from dispatch. Credit is consumed only by a live slot.
  val free = RegInit(VecInit(slots.map(i => (32+i).U(c.tag.W))))
  val recycle = RegInit(VecInit((0 until 16).map(i => (32+n+i).U(c.tag.W))))
  val rename = RegInit(VecInit((0 until 32).map(_.U(c.tag.W))))
  val maps = Mem(n, Vec(32, tag()))
  val stacks = Mem(n, new ReturnState(8))
  val sqHead = RegInit(0.U(c.ticket.W))
  val sqTail = RegInit(0.U(c.ticket.W))
  val sq = new PendingStores(DeepWindow.ptwin.copy(storeDepth = c.stores), sqHead)
  val redirect = Wire(Bool())
  val cut = Wire(idx())
  val target = Wire(word())
  val steerNow = Wire(Bool())
  val refill = if (c.registerCut) redirect else false.B
  val kill = bits(slots.map(i => redirect && age(i.U(c.index.W)) > age(cut)))
  val stack = RegInit(0.U.asTypeOf(new ReturnState(8)))
  val dispatchedStack = RegInit(0.U.asTypeOf(new ReturnState(8)))
  def changeStack(s: ReturnState, inst: UInt, link: UInt, active: Bool) = {
    val next = WireDefault(s)
    val (pop, push) = ReturnHint.action(inst)
    when(active && push) {
      next.words(0) := link(31,2)
      when(!pop || !s.valid(0)) {
        next.valid := Cat(s.valid(6,0), true.B)
        for (i <- 1 until 8) { next.words(i) := s.words(i-1) }
      }
    }.elsewhen(active && pop) {
      next.valid := s.valid >> 1
      for (i <- 0 until 7) { next.words(i) := s.words(i+1) }
    }
    next
  }

  // One four-word instruction port, one predicted taken transition per
  // beat. The FIFO has no end-of-block delimiter in its dequeue rule.
  val fetch = RegInit("h80000000".U(32.W))
  io.fetchPc := fetch
  // In the longer-history experiment, retain 2-bit saturating counters
  // but hash each PC with its last ten conditional outcomes. A small
  // speculative copy advances at fetch, so a short loop need not wait
  // for retirement to see its previous prediction. One validity vector
  // discards all tentative histories on correction. Only commit trains.
  val pcRows = if (c.pattern) 512 else 256
  val depth = if (c.pattern) 10 else 2
  def directionIndex(pc: UInt): UInt =
    if (c.pattern) pc(10,2) ^ pc(18,10) else pc(9,2)
  def counterIndex(row: UInt, h: UInt): UInt =
    if (c.pattern) row ^ h(8,0) ^ h(9,3) else row
  val history = RegInit(VecInit(Seq.fill(pcRows)(0.U(depth.W))))
  val speculative = if (c.pattern) Some(Reg(Vec(pcRows, UInt(depth.W)))) else None
  val speculate = RegInit(0.U(pcRows.W))
  val predictions = collection.mutable.ArrayBuffer.empty[UInt]
  val table = RegInit(VecInit(Seq.fill(pcRows)(
    VecInit(Seq.tabulate(4)(i => (if (i%2 == 1) 2 else 1).U(2.W))))))
  val queue = Mem(16, new PredictedWord)
  val qHead = RegInit(0.U(4.W))
  val qTail = RegInit(0.U(4.W))
  val count = RegInit(0.U(5.W))
  // A registered cut still steers the PC on the resolving edge. On
  // the following edge invalidate the old queue, but admit exactly the
  // corrected packet using the checkpoint's stack, not the rejected path.
  val predictStack = if (c.registerCut) Mux(refill, stacks(cut), stack) else stack
  val push = Wire(Vec(4, Bool()))
  val follow = Wire(Vec(4, Bool()))
  val packet = lanes.map { i =>
    val f = Wire(new PredictedWord)
    val pc = fetch + (4*i).U
    val w = io.fetch(i).inst
    val addr = directionIndex(pc)
    val recent = speculative.map(h => Mux(speculate(addr) && !refill, h(addr), history(addr)))
      .getOrElse(history(addr))
    val jal = w(6,0) === RiscvOpcodes.JAL
    val cond = w(6,0) === RiscvOpcodes.BRANCH
    val immJ = Cat(Fill(12,w(31)), w(19,12), w(20), w(30,21), false.B)
    val immB = Cat(Fill(20,w(31)), w(7), w(30,25), w(11,8), false.B)
    f.pc := pc
    f.word := io.fetch(i)
    f.ras := ReturnHint.canonical(w) && predictStack.valid(0)
    follow(i) := jal || (cond && table(counterIndex(addr, recent))(recent(1,0))(1)) || f.ras
    f.next := Mux(f.ras, Cat(predictStack.words(0), 0.U(2.W)),
      Mux(follow(i), pc + Mux(jal, immJ, immB), pc + 4.U))
    push(i) := (if (i == 0) !halted && (refill || (!redirect && count <= 12.U))
      else push(i-1) && !follow(i-1))
    when(push(i)) { queue(qTail+i.U) := f }
    speculative.foreach { h =>
      val spec = push(i) && cond
      when(spec) { h(addr) := Cat(recent(depth-2,0), follow(i)) }
      predictions += Mux(spec, UIntToOH(addr, pcRows), 0.U(pcRows.W))
    }
    f
  }
  val firstCount = PopCount(push)
  val firstNext = VecInit(packet)((firstCount-1.U)(1,0)).next
  val firstStack = lanes.foldLeft(predictStack) { (s, i) =>
    changeStack(s, packet(i).word.inst, packet(i).pc + 4.U, push(i))
  }

  // Braid: read two four-word regions in parallel. A tagged last-successor
  // table guesses the second address; sequential fall-through on a miss.
  // A stale guess costs supply only. The original packet retains priority.
  val extension = if (c.secondBlock) {
    val index = fetch(10,2)
    val present = RegInit(0.U(512.W))
    val successors = Mem(512, UInt(51.W))
    val entry = successors(index)
    val hit = present(index) && entry(50,30) === fetch(31,11)
    val secondPc = Mux(hit, Cat(entry(29,0), 0.U(2.W)), fetch + 16.U)
    fetch2Pc.get := secondPc
    when(push(0)) {
      successors(index) := Cat(fetch(31,11), firstNext(31,2))
      present := present | UIntToOH(index, 512)
    }
    val room = refill || count <= 8.U
    val matchPc = firstNext === secondPc
    val take = Wire(Vec(4, Bool()))
    val turn = Wire(Vec(4, Bool()))
    val extra = lanes.map { i =>
      val f = Wire(new PredictedWord)
      val pc = secondPc + (4*i).U
      val w = fetch2.get(i).inst
      val addr = directionIndex(pc)
      val recent = Mux(speculate(addr) && !refill, speculative.get(addr), history(addr))
      // A loop can reach the same history row twice. Let the later
      // packet see the prediction from the earlier one.
      val h = lanes.foldLeft(recent) { (acc,j) =>
        val earlier = packet(j)
        val branch = earlier.word.inst(6,0) === RiscvOpcodes.BRANCH
        Mux(push(j) && branch && directionIndex(earlier.pc) === addr,
          Cat(acc(depth-2,0), follow(j)), acc)
      }
      val jal = w(6,0) === RiscvOpcodes.JAL
      val cond = w(6,0) === RiscvOpcodes.BRANCH
      val immJ = Cat(Fill(12,w(31)), w(19,12), w(20), w(30,21), false.B)
      val immB = Cat(Fill(20,w(31)), w(7), w(30,25), w(11,8), false.B)
      f.pc := pc
      f.word := fetch2.get(i)
      f.ras := ReturnHint.canonical(w) && firstStack.valid(0)
      turn(i) := jal || (cond && table(counterIndex(addr,h))(h(1,0))(1)) || f.ras
      f.next := Mux(f.ras, Cat(firstStack.words(0), 0.U(2.W)),
        Mux(turn(i), pc + Mux(jal,immJ,immB), pc + 4.U))
      take(i) := (if (i == 0) push(0) && room && matchPc else take(i-1) && !turn(i-1))
      when(take(i)) { queue(qTail + firstCount + i.U) := f }
      val spec = take(i) && cond
      when(spec) { speculative.get(addr) := Cat(h(depth-2,0), turn(i)) }
      predictions += Mux(spec, UIntToOH(addr, pcRows), 0.U(pcRows.W))
      f
    }
    val size = PopCount(take)
    val advanced = lanes.foldLeft(firstStack) { (s,i) =>
      changeStack(s, extra(i).word.inst, extra(i).pc + 4.U, take(i))
    }
    val watchRamExtra = WireDefault(size)
    val watchRamStale = WireDefault(push(0) && room && !matchPc)
    val watchRamBoth = WireDefault((take.asUInt & turn.asUInt).orR && (push.asUInt & follow.asUInt).orR)
    Seq(watchRamExtra,watchRamStale,watchRamBoth).foreach(x => dontTouch(x))
    assert(!take(0) || (firstNext === extra.head.pc && room && push(0)))
    Some((extra, size, Mux(take(0), VecInit(extra)((size-1.U)(1,0)).next, firstNext), advanced))
  } else None
  if (c.pattern) {
    speculate := Mux(redirect, 0.U, speculate) | union(predictions.toSeq)
  }
  val ingress = extension.map(t => firstCount +& t._2).getOrElse(firstCount)
  val nextFetch = extension.map(_._3).getOrElse(firstNext)
  val fetchedStack = extension.map(_._4).getOrElse(firstStack)
  when(ingress.orR) { fetch := nextFetch; stack := fetchedStack }
  events.predictedTaken := (push.asUInt & follow.asUInt).orR.asUInt

  // Per-slot checkpoint after each control, including preceding writers
  // from this same rename group. Restore is independent of head progress.
  val alloc = Wire(Vec(4, Bool()))
  // A registered redirect can allocate the non-store prefix of the
  // corrected fetch directly behind the surviving control. Do not
  // reserve a new ticket on the edge which rewinds the store queue.
  val direct = if (c.refillDispatch) refill else false.B
  val recoveredTail = cut + 1.U
  val restoreTicket = entries(cut).ticket
  // Fall through a short FIFO. New words are still written into
  // the ring. Advance its read cursor only by the admitted prefix.
  val queued = Mux(direct, 0.U, count)
  val incoming = lanes.map { i =>
    val old = queue(qHead+i.U)
    if (c.refillDispatch) {
      val offset = (i.U(3.W) - queued)(1,0)
      val main = VecInit(packet)(offset)
      val fresh = extension.map { t =>
        Mux(offset < firstCount, main, VecInit(t._1)((offset - firstCount)(1,0)))
      }.getOrElse(main)
      Mux(i.U < queued, old, fresh)
    } else old
  }
  val supply = if (c.refillDispatch) queued + ingress else count
  val start = if (c.refillDispatch) Mux(direct, recoveredTail, tail) else tail
  val initialMap = if (c.refillDispatch) Mux(direct, maps(cut), rename) else rename
  val initialStack = if (c.refillDispatch) Mux(direct, stacks(cut), dispatchedStack) else dispatchedStack
  val decode = incoming.map(f => Scalar.decode(f.pc, f.word, zmmul = true))
  val stores = decode.map(_.c.memWrite)
  val positions = lanes.map(i => start + i.U)
  val offsets = lanes.map(i => if (i == 0) 0.U else PopCount(stores.take(i)))
  val firstTicket = if (c.refillDispatch) Mux(direct, restoreTicket, sqTail) else sqTail
  val tickets = offsets.map(firstTicket + _)
  val sqFree = c.stores.U - (sqTail - sqHead)
  val surviving = if (c.refillDispatch) Mux(direct, age(cut) +& 1.U, used) else used
  val credit = n.U - surviving
  val nextMap = lanes.foldLeft((initialMap, initialStack)) { case ((map, ras), i) =>
    val op = decode(i)
    val pc = incoming(i).pc
    val k = positions(i)
    val slot = Wire(new PackedSlot(c))
    val required = offsets(i) +& stores(i)
    if (c.refillDispatch) {
      val allowSlot = Mux(direct, !required.orR, required <= sqFree)
      alloc(i) := allowSlot && !halted && i.U < supply && i.U < credit
    } else {
      alloc(i) := !redirect && !halted && i.U < count && i.U < credit &&
        required <= sqFree
    }
    slot.fetch := incoming(i)
    slot.a := Mux(op.useA, map(op.dec.rs1), 0.U)
    slot.b := Mux(op.useB, map(op.dec.rs2), 0.U)
    slot.dst := free(k)
    slot.old := Mux(op.writes, map(op.dec.rd), slot.dst)
    slot.rd := Mux(op.writes, op.dec.rd, 0.U)
    slot.ticket := tickets(i)
    val updated = WireDefault(map)
    when(alloc(i) && op.writes) { updated(op.dec.rd) := slot.dst }
    val newStack = changeStack(ras, op.inst, pc + 4.U, alloc(i))
    when(alloc(i)) {
      entries(k) := slot
      when(op.control) { maps(k) := updated; stacks(k) := newStack }
    }
    sq.reserve(tickets(i), op.inst(13,12), alloc(i) && stores(i))
    (updated, newStack)
  }
  val added = PopCount(alloc)
  val addMask = union(lanes.map(i => oh(positions(i), alloc(i))))
  val addTags = union(lanes.map(i => Mux(alloc(i), UIntToOH(free(positions(i)), c.phys), 0.U)))
  rename := nextMap._1
  dispatchedStack := nextMap._2
  tail := tail + added
  qHead := qHead + added
  qTail := qTail + ingress
  count := count + ingress - added
  sqTail := sqTail + PopCount(lanes.map(i => alloc(i) && stores(i)))
  sq.rewind(restoreTicket, redirect)
  when(redirect) {
    if (!c.registerCut) { stack := stacks(cut) }
    if (c.refillDispatch) {
      tail := recoveredTail + added
      assert(!(alloc.asUInt & bits(stores)).orR)
      assert(added <= ingress && added <= credit)
    } else {
      dispatchedStack := stacks(cut)
      rename := maps(cut)
      tail := cut + 1.U
    }
    sqTail := restoreTicket
    if (c.registerCut) {
      if (c.refillDispatch) {
        qHead := qTail + added
        count := ingress - added
      } else {
        qHead := qTail
        count := ingress
      }
    } else {
      qTail := 0.U; qHead := 0.U; count := 0.U
    }
  }
  when(steerNow) { fetch := target }

  // Grant in age order within each bank. In the pooled experiment any
  // ready slot can take any path. First grant of a split store collects
  // whichever operand has arrived. The second sees both stable names.
  val haveA = RegInit(0.U(n.W))
  val haveB = RegInit(0.U(n.W))
  val earlyWake = WireDefault(0.U(c.phys.W))
  // A provisional wake can enter the priority tree as soon as the
  // two registered read tags are known. Denial masks only dependent
  // selections. Unrelated arithmetic and other split stores keep moving.
  val poison = WireDefault(0.U(c.phys.W))
  val retry = WireDefault(false.B)
  val available = ready | earlyWake
  // Compare two request and two response tags at each resident source.
  // This avoids routing the provisional offers through a global ready RAM.
  val hints = if (c.parallelRank || c.prefixRank) Some(Wire(Vec(4, Valid(tag())))) else None
  def sourceReady(t: UInt) = hints.map { hs =>
    ready(t) || hs.map(h => h.valid && h.bits === t).reduce(_ || _)
  }.getOrElse(available(t))
  val aReady = bits(slots.map(i => sourceReady(entries(i).a)))
  val bReady = bits(slots.map(i => sourceReady(entries(i).b)))
  val storeMask = bits(slots.map(i => entries(i).store))
  val candidates = pending & ((aReady & bReady) |
    (storeMask & ((aReady & ~haveA) | (bReady & ~haveB))))
  // Concatenate the two portions of the circular window in age order.
  // Each subtree exports up to four local one-hot selections and a unary
  // occupancy. A parent appends exactly the left-over prefix of the second
  // child. This avoids four serial, full-window priority encoders.
  private def rank(m: UInt): (Seq[UInt], Seq[Bool]) = {
    val width = m.getWidth
    if (width == 1) (Seq(m), Seq(m(0)))
    else {
      val half = width / 2
      val (lo, a) = rank(m(half-1,0))
      val (hi, b) = rank(m(width-1,half))
      val lowCount = (0 to a.size).map(j =>
        (if (j == 0) true.B else a(j-1)) && (if (j == a.size) true.B else !a(j)))
      val joined = (0 until math.min(4,width)).map { r =>
        val positions = (0 to math.min(a.size,r)).filter(j => r-j < b.size)
        // A one-candidate Mux1H alone need not mask an unselected
        // input. Explicitly zero the absent suffix at every tree level.
        val right = union(positions.map(j => Mux(lowCount(j), hi(r-j), 0.U(half.W))))
        val active = positions.map(j => lowCount(j) && b(r-j)).reduce(_ || _)
        (Cat(right, lo.lift(r).getOrElse(0.U(half.W))), a.lift(r).getOrElse(false.B) || active)
      }
      joined.unzip
    }
  }
  // Keep individual grant vectors within eight-slot segments. Only four
  // unary occupancy bits cross a segment boundary. A parallel prefix then
  // gives every segment its lane offsets, saturated at four predecessors.
  private def segmentRank(m: UInt): Seq[UInt] = {
    val segments = (0 until m.getWidth/8).map(j => rank(m(8*j+7,8*j)))
    val prefix = Iterator.iterate(1)(_ * 2).takeWhile(_ < segments.size)
      .foldLeft(segments.map(_._2)) { case (previous, step) =>
        previous.indices.map { i =>
          val u = previous(i)
          if (i < step) u else {
            val v = previous(i-step)
            lanes.map(r => (0 until r).foldLeft(u(r) || v(r)) { (yes, k) =>
              yes || (u(k) && v(r-1-k))
            })
          }
        }
      }
    lanes.map { r =>
      val parts = segments.indices.map { j =>
        val local = segments(j)._1
        if (j == 0) local(r) else {
          val earlier = prefix(j-1)
          union((0 to r).map { k =>
            val exactly = !earlier(k) && (if (k == 0) true.B else earlier(k-1))
            Mux(exactly, local(r-k), 0.U(8.W))
          })
        }
      }
      Cat(parts.reverse)
    }
  }
  val upper = if (c.parallelRank || c.prefixRank) bits(slots.map(i => head <= i.U))
    else ~(UIntToOH(head, n) - 1.U)
  val localWinners = if (c.parallelRank) Some(Wire(mask())) else None
  // One independent local priority encoder per quarter of the window.
  // Compare only the four winners. A bank cannot supply a second normal
  // candidate even if another bank is empty. Lane zero still receives
  // the oldest winner and only an otherwise spare lane three may borrow.
  val proposed = if (c.striped) {
    val banks = lanes.map(i => slots.filter(_ % 4 == i))
    val wins = banks.map { bank =>
      val hits = bits(bank.map(j => candidates(j)))
      val high = bits(bank.map(j => candidates(j) && upper(j)))
      val take = Mux(high.orR, PriorityEncoderOH(high), PriorityEncoderOH(hits))
      bits(slots.map(j => if (bank.contains(j)) take(j/4) else false.B))
    }
    if (c.parallelRank) {
      // A bank beats slot k iff it has ANY eligible slot before k.
      // Rank and load quota need not wait for encoded winner ages.
      // Use constant slices on each side of the circular boundary.
      val halves = banks.map { bank =>
        val hi = bits(slots.map(j => if (bank.contains(j)) candidates(j) && upper(j) else false.B))
        val lo = bits(slots.map(j => if (bank.contains(j)) candidates(j) && !upper(j) else false.B))
        (hi, lo)
      }
      val winners = union(wins)
      localWinners.get := winners
      val loads = bits(slots.map(j => entries(j).inst(6,0) === RiscvOpcodes.LOAD))
      val loadBank = bits(wins.map(w => (w & loads).orR))
      val older = slots.map { k =>
        def prefix(x: UInt) = if (k == 0) false.B else x(k-1,0).orR
        bits(lanes.map { i =>
          val (hi, lo) = halves(i)
          if (k % 4 == i) false.B
          else Mux(upper(k), prefix(hi), hi.orR || prefix(lo))
        })
      }
      val place = older.map(PopCount(_))
      val allowLoad = older.map(m => PopCount(m & loadBank) < 2.U)
      lanes.map(r => bits(slots.map { k =>
        val accept = if (r < 2) true.B else !loads(k) || allowLoad(k)
        winners(k) && place(k) === r.U && accept
      }))
    } else {
      // Distinct positions have distinct circular ages. The four by four
      // comparisons run in parallel, without a full-window sorting tree.
      val ages = wins.map(w => age(OHToUInt(w)))
      val present = wins.map(_.orR)
      val places = lanes.map(i => PopCount(lanes.filter(_ != i).map(j =>
        present(j) && ages(j) < ages(i))))
      lanes.map(r => union(lanes.map(i => Mux(places(i) === r.U, wins(i), 0.U(n.W)))))
    }
  } else if (c.prefixRank) {
    segmentRank(Cat(candidates & ~upper, candidates & upper)).map(g =>
      g(2*n-1,n) | g(n-1,0))
  } else if (c.pooled) {
    val bottom = UIntToOH(head, n) - 1.U
    rank(Cat(candidates & bottom, candidates & ~bottom))._1.map(g =>
      g(2*n-1,n) | g(n-1,0))
  } else lanes.map { i =>
    val bank = slots.filter(_ % 4 == i).map(j => BigInt(1) << j).sum.U(n.W)
    if (!c.localSelect) first(candidates & bank, head)
    else {
      val hits = candidates & bank
      val recent = hits & upper
      Mux(recent.orR, PriorityEncoderOH(recent), PriorityEncoderOH(hits))
    }
  }
  // An excess read deliberately remains ready in the issue window. Do
  // not turn it into an ordered operation just because two ports are busy.
  val scheduled = if (!c.pace || c.parallelRank) proposed else if (c.pooled) {
    val isLoad = bits(slots.map(j => entries(j).inst(6,0) === RiscvOpcodes.LOAD))
    val requesting = proposed.map(g => (g & isLoad).orR)
    lanes.map(i => if (i < 2) proposed(i) else
      Mux(requesting(i) && PopCount(requesting.take(i)) >= 2.U, 0.U(n.W), proposed(i)))
  } else if (c.localSelect) {
    // Every grant in the upper suffix precedes every grant in the
    // lower prefix. Compare the one-hot indices directly. In parallel,
    // gather operands and the independent integer wake for each bank.
    val isLoad = bits(slots.map(j => entries(j).inst(6,0) === RiscvOpcodes.LOAD))
    val load = proposed.map(g => (g & isLoad).orR)
    val beforeWrap = proposed.map(g => (g & upper).orR)
    val lower = proposed.map(g => g - 1.U)
    lanes.map { i =>
      val older = lanes.filter(_ != i).map { j =>
        load(j) && Mux(beforeWrap(i) === beforeWrap(j),
          (proposed(j) & lower(i)).orR, beforeWrap(j))
      }
      Mux(load(i) && PopCount(older) >= 2.U, 0.U(n.W), proposed(i))
    }
  } else {
    val key = proposed.map(g => OHToUInt(g))
    val load = lanes.map(i => proposed(i).orR && entries(key(i)).inst(6,0) === RiscvOpcodes.LOAD)
    lanes.map { i =>
      val older = lanes.filter(_ != i).map(j => load(j) && age(key(j)) < age(key(i)))
      Mux(load(i) && PopCount(older) >= 2.U, 0.U(n.W), proposed(i))
    }
  }
  // Mask before consuming issue credit or recording a store half. The
  // tentative wake only applies to a load, never to a destination of
  // an unrelated instruction in this grant group.
  val denied = if (c.localSelect) bits(slots.map(i =>
    poison(entries(i).a) || poison(entries(i).b))) else 0.U(n.W)
  // One additional RAW edge inside a grant group. Use the fourth
  // integer lane only if ordinary arbitration has left it empty.
  // This is not fusion. Both operations own a name and a retirement.
  val ordinary = scheduled.map(g => g & ~denied)
  def shortLogic(e: PackedSlot, immediate: Boolean): Bool = {
    val w = e.inst
    val fn = w(14,12)
    val imm = w(6,0) === RiscvOpcodes.OP_IMM
    val shift = fn === 1.U || fn === 5.U
    val base = w(31,25) === 0.U || (fn === 5.U && w(31,25) === 32.U)
    val legal = (imm && (!shift || base)) ||
      (!immediate.B && w(6,0) === RiscvOpcodes.OP && base)
    !e.fetch.word.error && legal && (fn === 1.U || fn(2))
  }
  val companion = if (c.linkLogic) {
    // The adjacent younger slot has no second source. Match physical
    // names, not architectural encodings. Never wrap past the youngest.
    val adjacent = bits(slots.map { k =>
      val j = (k+n-1)%n
      val p = entries(j)
      val q = entries(k)
      head =/= k.U && pending(k) && !aReady(k) && bReady(k) &&
        p.rd.orR && q.a === p.dst && shortLogic(p, false) && shortLogic(q, true)
    })
    val laneZero = ordinary(0)
    val successor = Cat(laneZero(n-2,0), laneZero(n-1))
    Mux(ordinary.last.orR, 0.U(n.W), successor & adjacent)
  } else 0.U(n.W)
  // Knot: first preserve every normal grant and Span's adjacent pair.
  // Two free execution slots can then consume either or both integer
  // results of the first two ports. This is one edge, never a chain
  // through an unbounded depth of ALUs. Producers and consumers retain
  // independent ROB entries, destination names and fault records.
  val original = if (c.linkLogic) ordinary.updated(3, ordinary.last | companion) else ordinary
  def simpleInteger(inst: UInt): Bool = {
    val op = inst(6,0)
    val fn = inst(14,12)
    val base = inst(31,25) === 0.U
    val alt = inst(31,25) === 32.U
    (op === RiscvOpcodes.OP && (base || (alt && (fn === 0.U || fn === 5.U)))) ||
      (op === RiscvOpcodes.OP_IMM && (base || (fn =/= 1.U && fn =/= 5.U) || (alt && fn === 5.U))) ||
      op === RiscvOpcodes.LUI || op === RiscvOpcodes.AUIPC
  }
  val extraGrants = if (c.cascade) {
    val firstTwo = original.take(2).map(g => Mux1H(g, entries))
    val producer = firstTwo.zipWithIndex.map { case (e,i) =>
      original(i).orR && e.rd.orR && !e.fetch.word.error && simpleInteger(e.inst)
    }
    def carried(t: UInt) = firstTwo.indices.map(i =>
      producer(i) && t === firstTwo(i).dst).reduce(_ || _)
    val load = bits(slots.map(i => entries(i).inst(6,0) === RiscvOpcodes.LOAD))
    val freeReads = 2.U - PopCount(original.map(g => (g & load).orR))
    val waiting = pending & ~candidates & ~companion
    val possible = bits(slots.map { j =>
      val x = entries(j)
      val op = x.inst(6,0)
      val consumer = simpleInteger(x.inst) || op === RiscvOpcodes.BRANCH ||
        op === RiscvOpcodes.JALR || load(j)
      waiting(j) && !x.fetch.word.error && consumer &&
        (aReady(j) || carried(x.a)) && (bReady(j) || carried(x.b))
    })
    def fill(lane: Int, options: UInt, canRead: Bool): UInt = {
      val legal = options & Mux(canRead, Fill(n,true.B), ~load)
      Mux(original(lane).orR, 0.U(n.W), first(legal, head))
    }
    val third = fill(2, possible, freeReads.orR)
    val fourth = fill(3, possible & ~third, freeReads > (third & load).orR)
    Seq(0.U(n.W), 0.U(n.W), third, fourth)
  } else Seq.fill(4)(0.U(n.W))
  val grants = if (c.cascade) lanes.map(i => original(i) | extraGrants(i)) else original
  val links = if (c.cascade) companion | union(extraGrants) else companion
  val eligible = if (c.linkLogic) candidates | links else candidates
  val linkedA = if (c.linkLogic) aReady | links else aReady
  val linkedB = if (c.cascade) bReady | links else bReady
  val chosen = union(grants)
  if (c.pooled) {
    for (g <- proposed) { assert(PopCount(g) <= 1.U) }
    assert(PopCount(chosen) === PopCount(grants.map(_.orR)))
    assert((chosen & ~eligible) === 0.U)
  }
  val finished = chosen & linkedA & linkedB
  val allow = !redirect && !halted && !retry
  val issue = lanes.map(i => grants(i).orR && allow)
  val capture = if (c.localSelect) proposed else grants
  val selection = capture.map(g => OHToUInt(g))
  val selected = if (c.localSelect) capture.map(g => Mux1H(g, entries))
    else if (c.pooled) grants.map(g => Mux1H(g, entries))
    else selection.map(k => entries(k))
  val ex = selected.map(x => RegNext(x))
  val pos = selection.map(k => RegNext(k))
  val exValid = issue.map(g => RegNext(g, false.B))
  val fields = if (c.localSelect || c.parallelRank || c.prefixRank) capture.map(g =>
    RegNext(Cat((g & bReady).orR, (g & linkedA).orR)))
    else selection.map(k => RegNext(Cat(linkedB(k), linkedA(k))))
  val fromZero = if (c.linkLogic) Some(Wire(word())) else None
  val useZero = if (c.linkLogic) RegNext(allow && companion.orR, false.B) else false.B
  if (c.linkLogic) {
    val watchRamLink = WireDefault(allow && companion.orR)
    dontTouch(watchRamLink)
    when(useZero) {
      assert(exValid(0) && exValid(3) && pos(3) === (pos(0) +% 1.U))
      assert(ex(0).rd.orR && ex(0).dst === ex(3).a)
      assert(shortLogic(ex(0), false) && shortLogic(ex(3), true))
      assert(!kill(pos(0)) || kill(pos(3)))
    }
  }
  // Derive the integer wake directly from the granted resident entries.
  // This removes the selected-name gather followed by a binary decoder.
  if (c.striped || c.prefixRank) {
    // Only loads can lose a grant to the port quota. No load receives
    // this fast integer wake, so start it before rank and quota resolve.
    val wakeMask = if (c.prefixRank) union(proposed) | companion
      else localWinners.map(_ | companion).getOrElse(chosen)
    val bySlot = slots.map { j =>
      val e = entries(j)
      val fast = e.rd.orR && !ScalarProduct.accepts(e.inst) &&
        e.inst(6,0) =/= RiscvOpcodes.LOAD
      Mux(wakeMask(j) && fast, UIntToOH(e.dst, c.phys), 0.U(c.phys.W))
    }
    writeReady += Mux(allow, union(bySlot), 0.U(c.phys.W))
  }
  val cascadeData = if (c.cascade) Some(Wire(Vec(2,word()))) else None
  val cascadeActive = if (c.cascade) {
    val group = bits(extraGrants.map(_.orR))
    val watchRamChains = WireDefault(Mux(allow, PopCount(group), 0.U))
    dontTouch(watchRamChains)
    RegNext(Mux(allow, group, 0.U), 0.U(4.W))
  } else 0.U(4.W)
  val execution = lanes.map { i =>
    val e = ex(i)
    val op = Scalar.decode(e.fetch.pc, e.fetch.word, zmmul = true)
    // A rejection of either provisional input cancels this complete
    // execute group. Never let the dependent write without its producer.
    def input(t: UInt): UInt = {
      if (c.cascade && i >= 2) {
        val hits = (0 until 2).map(j => cascadeActive(i) && exValid(j) &&
          ex(j).rd.orR && t === ex(j).dst && simpleInteger(ex(j).inst))
        for (j <- 0 until 2) {
          when(hits(j)) {
            assert(exValid(i) && age(pos(j)) < age(pos(i)))
            assert(!kill(pos(j)) || kill(pos(i)))
          }
        }
        Mux(hits.reduce(_ || _), Mux1H(hits, cascadeData.get), operand(t))
      } else operand(t)
    }
    val a = if (c.linkLogic && i == 3) Mux(useZero, fromZero.get, input(e.a))
      else input(e.a)
    val b = input(e.b)
    val r = Scalar.execute(op, a, b, io.byteWindow, parallel = true)
    if (i < 2) cascadeData.foreach(_(i) := r.data)
    if (i == 0) fromZero.foreach(_ := r.data)
    val mul = Module(new LaneMultiplier)
    mul.io.a := a
    mul.io.b := b
    mul.io.fn := e.inst(13,12)
    (op, r, mul.io.result)
  }
  val outcomes = execution.map(_._2)
  val nextPC = outcomes.map(r => Mux(r.taken, r.target, r.pc + 4.U))
  // A rejected offer in Silk cancels selection only. Flight has
  // already granted the consumer and must cancel its execution too.
  val undoExecute = if (c.aheadRead) retry else false.B
  val misses = lanes.map { i =>
    val valid = if (c.registerCut) exValid(i) && !kill(pos(i)) else exValid(i)
    valid && !undoExecute && execution(i)._1.control && outcomes(i).cause === Cause.none &&
      nextPC(i) =/= ex(i).fetch.next
  }
  val oldest = lanes.map(i => misses(i) && lanes.filter(_ != i).map(j =>
    !misses(j) || age(pos(i)) < age(pos(j))).reduce(_ && _))
  steerNow := misses.reduce(_ || _)
  val selectedCut = Mux1H(oldest, pos)
  redirect := (if (c.registerCut) RegNext(steerNow, false.B) else steerNow)
  cut := (if (c.registerCut) RegNext(selectedCut) else selectedCut)
  target := Mux1H(oldest, nextPC)
  val accept = lanes.map(i => exValid(i) && !kill(pos(i)) && !undoExecute)
  val complete = collection.mutable.ArrayBuffer.empty[UInt]
  val late = collection.mutable.ArrayBuffer.empty[UInt]
  val active = lanes.map(i => accept(i) && fields(i).andR)
  val multiply = ex.map(e => ScalarProduct.accepts(e.inst))
  for (i <- lanes) {
    val r = outcomes(i)
    val s = selected(i)
    val e = ex(i)
    val k = pos(i)
    val real = active(i)
    val alu = real && !multiply(i) && !r.memory
    val fast = s.rd.orR && !ScalarProduct.accepts(s.inst) && s.inst(6,0) =/= RiscvOpcodes.LOAD
    if (c.localSelect) {
      // Integer instructions are never throttled by the load quota.
      // Decode each resident destination before priority selection.
      val names = slots.filter(_ % 4 == i).map { j =>
        val x = entries(j)
        val early = x.rd.orR && !ScalarProduct.accepts(x.inst) &&
          x.inst(6,0) =/= RiscvOpcodes.LOAD
        Mux(early && proposed(i)(j) && !denied(j), UIntToOH(x.dst, c.phys), 0.U(c.phys.W))
      }
      writeReady += Mux(allow, union(names), 0.U(c.phys.W))
    } else if (!c.striped && !c.prefixRank) wake(s.dst, issue(i) && fast)
    write(e.dst, r.data, alu && e.rd.orR)
    when(real) { result(k) := r }
    sq.collect(e.ticket, r.data, r.storeData, Mux(accept(i) && e.store, fields(i), 0.U))
    complete += oh(k, real && !multiply(i) && (!r.load || r.cause =/= Cause.none))
    // Three internal cuts plus registered M4, one grant per lane per
    // cycle. Cancel a losing path at every cut, even if its slot is
    // immediately reused by the corrected stream.
    val (mv, mk, mt) = (1 to 3).foldLeft((real && multiply(i), k, e.dst)) {
      case ((v, key, dest), _) =>
        val next = RegNext(key)
        (RegNext(v, false.B) && !kill(next), next, RegNext(dest))
    }
    write(mt, execution(i)._3, mv)
    wake(mt, mv)
    complete += oh(mk, mv)
    events.issuePc(i) := s.fetch.pc
  }
  // Do not double-count an operand collected by a split store when
  // an entire execute beat is cancelled. Restore just those grants,
  // never a killed suffix or a completed older instruction.
  val replay = if (c.aheadRead) {
    val previous = RegNext(Mux(allow, chosen, 0.U(n.W)), 0.U(n.W))
    Mux(retry, previous, 0.U(n.W))
  } else 0.U(n.W)
  pending := (((pending | replay) & ~Mux(!allow, 0.U, finished)) & ~kill) | addMask
  def collect(old: UInt, source: UInt): UInt = {
    val merged = old | Mux(allow, chosen & source, 0.U)
    val next = if (c.aheadRead)
      (merged & ~replay) | (RegNext(old, 0.U(n.W)) & replay)
    else merged
    next & ~addMask
  }
  haveA := collect(haveA, aReady)
  haveB := collect(haveB, bReady)

  // Compact prefix retirement, even across bank 3 -> 0. The first
  // binding access has priority over private reads. Neither eligibility
  // nor the address of that transfer can depend on ready/error.
  val commitIndex = lanes.map(i => head + i.U)
  val commits = commitIndex.map(k => entries(k))
  val records = commitIndex.map(k => result(k))
  val arrived = lanes.map { i =>
    val valid = !halted && i.U < used && done(commitIndex(i))
    if (c.registerCut) valid && !kill(commitIndex(i)) else valid
  }
  val binding = lanes.map(i => records(i).memory && !saved(commitIndex(i)))
  val need = lanes.map { i =>
    val clear = (0 until i).map(j => arrived(j) && !binding(j) &&
      records(j).cause === Cause.none).foldLeft(true.B)(_ && _)
    clear && arrived(i) && records(i).cause === Cause.none && binding(i)
  }
  val ordered = need.reduce(_ || _)
  val request = Mux1H(need, records)
  val orderedLoad = Access(io.mem, ordered, request, io.byteWindow)
  val transfers = ordered && io.mem.ready
  val accepted = transfers && !io.mem.error
  val retiringStore = accepted && request.store
  val retiringLoad = accepted && request.load
  val loadName = Mux1H(need, commits.map(_.dst))
  write(loadName, orderedLoad, retiringLoad)
  wake(loadName, retiringLoad)
  sq.release(retiringStore, false.B)
  when(retiringStore) { sqHead := sqHead + 1.U }
  val retires = Wire(Vec(4,Bool()))
  val faults = Wire(Vec(4,Bool()))
  val continuing = Wire(Vec(4,Bool()))
  val wasSaved = Wire(Vec(4,Bool()))
  val rapid_watchRamAddr = Wire(Vec(4, word()))
  for (i <- lanes) {
    val k = commitIndex(i)
    val r = records(i)
    val e = commits(i)
    val inOrder = arrived(i) && (if (i == 0) true.B else continuing(i-1))
    val memFault = need(i) && transfers && io.mem.error
    faults(i) := inOrder && (r.cause =/= Cause.none || memFault)
    retires(i) := inOrder && !faults(i) && (!binding(i) || (need(i) && accepted))
    continuing(i) := retires(i) && (!binding(i) || (c.continueStore.B && r.store))
    wasSaved(i) := retires(i) && saved(k)
    rapid_watchRamAddr(i) := Mux(io.byteWindow, r.data, r.data & "hfffffffc".U)
    val out = io.retire(i)
    out.valid := retires(i)
    out.pc := e.fetch.pc
    out.inst := e.inst
    out.rd := e.rd
    out.data := Mux(need(i) && r.load, orderedLoad, Mux(e.rd.orR, read(e.dst), r.data))
    out.taken := r.taken
    when(faults(i)) {
      halted := true.B
      trap.pc := r.pc
      trap.cause := Mux(memFault, Mux(r.store, Cause.storeAccess, Cause.loadAccess), r.cause)
      trap.tval := Mux(memFault, r.data, r.tval)
    }
    when(retires(i)) {
      free(k) := recycle(k(3,0))
      recycle(k(3,0)) := e.old
    }
    val p = directionIndex(e.fetch.pc)
    val h = history(p)
    val counter = counterIndex(p, h)
    val ctr = table(counter)(h(1,0))
    when(retires(i) && e.inst(6,0) === RiscvOpcodes.BRANCH) {
      history(p) := Cat(h(depth-2,0), r.taken)
      table(counter)(h(1,0)) := Mux(r.taken, Mux(ctr.andR, ctr, ctr + 1.U), Mux(ctr.orR, ctr - 1.U, ctr))
    }
  }
  dontTouch(rapid_watchRamAddr)
  val retired = PopCount(retires)
  val remain = Mux(redirect, age(cut) +& 1.U, used)
  head := head + retired
  used := remain - retired + added

  // Two independent nonbinding reads. A singleton takes the spare port,
  // leaving the primary free for ordered traffic. Excess, denied or
  // ambiguous requests get a fresh binding read at retirement.
  val loads = bits(lanes.map(i => active(i) && outcomes(i).load && outcomes(i).cause === Cause.none))
  val one = PriorityEncoderOH(loads)
  val two = PriorityEncoderOH(loads & ~one)
  val offers = Seq(two, one)
  for (i <- lanes) {
    complete += oh(pos(i), loads(i) && !(one(i) || two(i)))
  }
  val states = Wire(Vec(2, UInt(5.W)))
  val forwarded = collection.mutable.ArrayBuffer.empty[UInt]
  val failed = collection.mutable.ArrayBuffer.empty[Bool]
  val revoked = collection.mutable.ArrayBuffer.empty[UInt]
  def extend(raw: UInt, inst: UInt): UInt = {
    val signed = !inst(14)
    MuxLookup(inst(13,12), raw)(Seq(
      0.U -> Cat(Fill(24, signed && raw(7)), raw(7,0)),
      1.U -> Cat(Fill(16, signed && raw(15)), raw(15,0))))
  }
  for (j <- 0 until 2) {
    val offer = offers(j)
    val k = RegNext(Mux1H(offer, pos))
    val t = RegNext(Mux1H(offer, ex.map(_.dst)))
    val ticket = RegNext(Mux1H(offer, ex.map(_.ticket)))
    val r = RegNext(Mux1H(offer, outcomes))
    // Name the unqualified reservation only in the early-compare
    // experiment. Preserve the earlier generated controls byte for byte.
    val reservation = if (c.prefixRank) RegNext(offer.orR, false.B) else false.B
    val valid = if (c.prefixRank) reservation && !kill(k)
      else RegNext(offer.orR, false.B) && !kill(k)
    val addr = Mux(io.byteWindow, r.data, r.data & "hfffffffc".U)
    val eligible = valid && permitPrivate.get && addr >= "h80000000".U && addr <= "h803ffffc".U
    val older = ticket =/= sqHead
    val (disjoint, covering, value) = sq.lookup(ticket, r.data, r.inst(13,12), eligible)
    val go = eligible && (!older || disjoint || covering)
    val (success, ram) = if (j == 0) {
      val privateBeat = go && !ordered
      privateRead.get := privateBeat
      when(privateBeat) { io.mem.addr := addr; io.mem.mask := 0.U; io.mem.wdata := 0.U }
      (privateBeat && io.mem.ready && !io.mem.error, io.mem.rdata)
    } else {
      val p = load2.get
      p.valid := go
      p.addr := addr
      (go && p.ready && !p.error, p.data)
    }
    states(j) := Cat(eligible, older, disjoint, covering, success)
    val raw = Mux(covering, value, Mux(io.byteWindow, ram, ram >> (r.data(1,0) << 3)))
    val data = extend(raw, r.inst)
    // Only a locally validated response can announce readiness. A failed
    // speculative read does not deliver data, raise a fault or unblock a consumer.
    // A registered read separates the SQ age/byte test and data mux
    // from replay, execution and the ready vector. Only the offered tag
    // wakes provisional consumers. A denied request retains its slot
    // for a binding access and can never write a register or take a trap.
    val (response, hit, key, tag, payload) = if (c.registeredRead) {
      val key = RegNext(k)
      val validNext = RegNext(valid, false.B) && !kill(key)
      (validNext, validNext && RegNext(success), key, RegNext(t), RegNext(data))
    } else (valid, success, k, t, data)
    val (v, slot, dest, wordIn) = (2 until math.max(2, c.loadGap-1)).foldLeft(
      (hit, key, tag, payload)) { case ((on, at, name, x), _) =>
      val next = RegNext(at)
      (RegNext(on, false.B) && !kill(next), next, RegNext(name), RegNext(x))
    }
    if (c.loadGap == 2) {
      if (c.registeredRead) forwarded += Mux(valid, UIntToOH(t, c.phys), 0.U)
      hints.foreach { hs =>
        // During a cut, grant permission is unconditionally false. Use
        // the registered reservation and the preceding successful beat
        // for tentative priority only. No grant or write can escape kill.
        hs(j).valid := (if (c.prefixRank) reservation else valid)
        hs(j).bits := t
        hs(j+2).valid := (if (c.prefixRank) RegNext(success, false.B) else hit)
        hs(j+2).bits := tag
      }
      val provisional = if (c.localSelect) response else hit
      forwarded += Mux(provisional, UIntToOH(tag, c.phys), 0.U)
      returns.foreach { ports =>
        ports(j).dest := tag
        ports(j).data := payload
        ports(j).valid := hit
      }
      val consumed = lanes.map(i => exValid(i) && !kill(pos(i)) &&
        ((fields(i)(0) && ex(i).a === tag) || (fields(i)(1) && ex(i).b === tag))).reduce(_ || _)
      if (c.localSelect) revoked += Mux(response && !hit, UIntToOH(tag, c.phys), 0.U)
      failed += response && !hit && consumed
    }
    write(dest, wordIn, v)
    wake(dest, v)
    late += oh(slot, v)
    complete += oh(slot, v) | oh(key, response && !hit)
  }
  if (c.aheadRead) {
    // Only the original one-clock schedule issues on address formation.
    val nextLoad = if (c.registeredRead) Seq.empty else
      lanes.map(i => Mux(loads(i), UIntToOH(ex(i).dst, c.phys), 0.U))
    earlyWake := union(forwarded.toSeq ++ nextLoad)
  } else if (c.loadGap == 2) earlyWake := union(forwarded.toSeq)
  if (c.localSelect && c.loadGap == 2) {
    poison := union(revoked.toSeq)
    assert((chosen & denied) === 0.U)
  }
  if (c.aheadRead) {
    retry := failed.reduce(_ || _)
    assert(!retry || !bits(issue).orR)
  }
  val rapid_watchRamState = Cat(states(0), wasSaved.asUInt, 0.U(2.W))
  val twin_watchRamSecond = WireDefault(states(1))
  dontTouch(rapid_watchRamState)
  dontTouch(twin_watchRamSecond)
  require(portNumber == 11)
  val marking = union(writeReady.toSeq)
  val clear = if (c.aheadRead) {
    // Only a one-clock ALU can already have announced a destination.
    // Invalidate those provisional names before replaying their producers.
    val revoke = lanes.map(i => Mux(retry && exValid(i) && ex(i).rd.orR,
      UIntToOH(ex(i).dst, c.phys), 0.U))
    addTags | union(revoke)
  } else addTags
  ready := (ready | marking) & ~clear
  initialized := (initialized | marking) & ~clear
  done := (done | union(complete.toSeq)) & ~addMask & ~kill
  saved := (saved | union(late.toSeq)) & ~addMask & ~kill

  // The existing driver exports compact retirement indices and byte
  // addresses. Preserve raw credits and readiness separately for profiling.
  val watchRamLive = WireDefault(used)
  val watchRamSupply = WireDefault(ingress)
  val watchRamReady = PopCount(eligible)
  val watchRamStall = Mux(!used.orR, 2.U(3.W), Mux(pending(head), 3.U,
    Mux(done(head), 5.U, 4.U)))
  val watchRamParts = VecInit(lanes.map(i => Mux(accept(i) && ex(i).store &&
    !fields(i).andR, fields(i), 0.U(2.W))))
  val watchRamStoreBlock = supply.orR && credit.orR && !alloc(0) && !redirect
  Seq(watchRamLive, watchRamSupply, watchRamReady, watchRamStall, watchRamParts,
    watchRamStoreBlock).foreach(x => dontTouch(x))
  events.occupiedRows := (used + 3.U) >> 2
  events.pending := PopCount(pending)
  // Count occupancy before any same-edge redirect frees a suffix.
  events.blockedRob := (if (c.refillDispatch) used === n.U else !credit.orR)
  events.redirect := redirect
  events.contention := (eligible & ~chosen).orR
  events.issueMask := bits(issue)
  val previousWake = RegNext(marking, 0.U)
  events.bypass := lanes.map(i => issue(i) && (previousWake(selected(i).a) ||
    previousWake(selected(i).b))).reduce(_ || _)
  events.allocated := added
  events.freed := retired
  events.memoryConflict := states.map(s => s(4) && !s(0)).reduce(_ || _)
  events.forwarded := states.map(s => s(1) && s(0)).reduce(_ || _)
  events.rasHit.get := lanes.map(i => retires(i) && commits(i).fetch.ras).reduce(_ || _)
  events.rasWrong.get := lanes.map(i => retires(i) && commits(i).fetch.ras &&
    commits(i).fetch.next =/= records(i).target).reduce(_ || _)
  io.issued := PopCount(issue)
  io.block := Mux(redirect, Block.redirect, Mux(ordered && !io.mem.ready, Block.waitMem,
    Mux(!used.orR, Block.fill, Block.full)))
  if (c.refillDispatch) {
    assert(qTail - qHead === count(3,0))
    assert(added <= supply && added <= credit)
  }
  assert(used <= n.U && count <= 16.U && sqTail - sqHead <= c.stores.U)
  assert(used(c.index-1,0) === tail - head)
  assert(retired <= remain && PopCount(need) <= 1.U)
  assert(!(ordered && privateRead.get))
  assert(!redirect || age(cut) < used)
  assert(!pending.orR || used.orR)
  assert(rename(0) === 0.U && ready(0))
}
