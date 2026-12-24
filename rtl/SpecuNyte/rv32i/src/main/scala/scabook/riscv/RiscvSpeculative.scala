// Licensed under the Solderpad Hardware License v 2.1
package scabook.riscv

import chisel3._
import chisel3.util._

/** Each fetch packet occupies one ROB row. The scheduler, completion RAM
  * and LSQ retain packet order even when both grants come from one bank.
  */
case class Window(width: Int = 2, entries: Int = 16, extraRegisters: Int = 0,
                  deep: Boolean = false, unified: Boolean = false, early: Boolean = false,
                  balanced: Boolean = false, retimed: Boolean = false,
                  drain: Boolean = false,
                  multiply: Option[(UInt, UInt, UInt) => UInt] = None,
                  laneStages: Int = 0, turnover: Boolean = false,
                  compound: Option[(UInt, UInt, UInt, UInt) => (UInt, UInt)] = None) {
  require(compound.isEmpty || (laneStages == 4 && turnover && width == 4))
  require(!turnover || (drain && extraRegisters >= 4 * width),
    "A sustained exchange needs the registered retirement plan and four spare rows of names")
  require(laneStages == 0 || (laneStages >= 3 && multiply.nonEmpty && drain))
  val localProducts = laneStages > 0
  val sharedProduct = if (localProducts) None else multiply
  require(multiply.isEmpty || drain, "Products require D7 registered recovery")
  require(!drain || retimed, "Registered recovery needs the retimed deep pipeline")
  require(!retimed || deep, "The registered write ports require DeepNyte's completion snapshots")
  require(!balanced || (unified && early), "Balanced recovery needs age-ordered grants and EX redirects")
  require(!(unified || early) || width == 2, "Issue/recovery controls use the two-wide window")
  require(isPow2(width) && width >= 2 && width <= 4)
  require(isPow2(entries) && entries >= 4 * width && extraRegisters >= 0)
  require(!deep || width == 4)
  val rows = entries / width
  val phys = 32 + entries + extraRegisters
  val tagBits = log2Ceil(phys)
  val rowBits = log2Ceil(rows)
  val slotBits = log2Ceil(entries)
}

class Decoded extends Bundle {
  val op = new Op
  val predicted = Bool()
}

class Renamed(p: Window) extends Bundle {
  val decoded = new Decoded
  val a = UInt(p.tagBits.W)
  val b = UInt(p.tagBits.W)
  val dest = UInt(p.tagBits.W)
  val old = UInt(p.tagBits.W)
}

class Scheduled(p: Window) extends Bundle {
  val u = new Renamed(p)
  val row = UInt(p.rowBits.W)
  val precedingStore = UInt(p.slotBits.W)
  val paired = p.compound.map(_ => Bool())
  val useB = p.compound.map(_ => Bool())
  val origin = if (p.unified) Some(UInt(log2Ceil(p.width).W)) else None
}

class Completion(p: Window) extends Bundle {
  val paired = p.compound.map(_ => Bool())
  val result = new Result
  val dest = UInt(p.tagBits.W)
  val old = UInt(p.tagBits.W)
  val miss = Bool()
  val forwarded = Bool()
  val value = UInt(32.W)
}

class Events(p: Window) extends Bundle {
  val occupiedRows = UInt((p.rowBits + 1).W)
  val pending = UInt((p.slotBits + 1).W)
  val bypass = Bool()
  val contention = Bool()
  val blockedRob = Bool()
  val blockedPrf = Bool()
  val memoryConflict = Bool()
  val forwarded = Bool()
  val redirect = Bool()
  val predictedTaken = UInt(3.W)
  val pairGrant = p.compound.map(_ => UInt(2.W))
  val pairRetire = p.compound.map(_ => UInt(2.W))
  val issueMask = UInt(p.width.W)
  val issuePc = Vec(p.width, UInt(32.W))
  val allocated = UInt(3.W)
  val freed = UInt(3.W)
}

/** Control-only outputs keep existing generated interfaces unchanged. */
class ControlEvents(p: Window) extends Bundle {
  val excessReady = Bool()
  val imbalanced = Bool()
  val sameBank = if (p.unified) Some(Bool()) else None
  val freeNames = if (p.early) Some(UInt(log2Ceil(p.phys - 32 + 1).W)) else None
  val retiringMiss = Bool()
}

class RiscvSpeculative(val p: Window = Window()) extends Module {
  import p._
  val io = IO(new CoreIO(width))
  val events = IO(Output(new Events(p)))
  val control = if (unified || early) Some(IO(Output(new ControlEvents(p)))) else None
  private val lanes = 0 until width
  private val rowsRange = 0 until rows
  def lanesOf[T <: Data](gen: => T): Vec[T] = Vec(width, gen)
  // Check the complete encoding. Bit 25 alone would also select DIV and REM.
  private def isProduct(inst: UInt): Bool =
    inst(6, 0) === RiscvOpcodes.OP && inst(31, 25) === 1.U && !inst(14)
  def bits(xs: Seq[Bool]): UInt = VecInit(xs).asUInt
  def slot(row: UInt, lane: Int): UInt = Cat(row, lane.U(log2Ceil(width).W))

  def location(op: Scheduled, port: Int): UInt = op.origin match {
    case Some(lane) => Cat(op.row, lane)
    case None => slot(op.row, port)
  }

  val halted = RegInit(false.B)
  val trap = RegInit(0.U.asTypeOf(new Trap))
  io.halted := halted
  io.trap := trap
  val pc = RegInit("h80000000".U(32.W))
  io.fetchPc := pc
  val head = RegInit(0.U(rowBits.W))
  val tail = RegInit(0.U(rowBits.W))
  val count = RegInit(0.U((rowBits + 1).W))
  val live = RegInit(VecInit(lanes.map(_ => 0.U(rows.W))))
  val pending = RegInit(VecInit(lanes.map(_ => 0.U(rows.W))))
  val complete = RegInit(VecInit(lanes.map(_ => 0.U(rows.W))))
  val completion = lanes.map(_ => Mem(rows, new Completion(p)))
  // DeepNyte adds an array-read stage before retirement. The original
  // and retimed pipelines snapshot both
  // possible heads so a successful pop need not cause a bubble. A delayed
  // done bit authorizes exactly the data sampled alongside it. Current
  // live bits exclude any prefix which has already retired.
  // A successful pop is the exact selector for the next pair of snapshots.
  // A redirect empties the window, so neither candidate can retire then.
  val pop = Wire(Bool())
  // Prepare a prefix alongside one row read. A terminal operation
  // (memory, redirect or trap) ends the packet. Its successors can be
  // reconsidered only after the terminal operation leaves the live set.
  val terminal = if (drain) Some(lanes.map(_ => Reg(Vec(rows, Bool())))) else None
  // A fault-free branch cannot need the memory handshake. Preclassify
  // it alongside the head read, while the row is still speculative.
  // Only the live retirement prefix may authorize training.
  // Port the sustained exchange from KryptoNyte 26d9f79. Only an
  // already completed, ordinary row may guarantee next-edge retirement.
  val promised = if (turnover) RegInit(false.B) else false.B
  val sampleRow = if (turnover) Mux(promised, head + 1.U, head) else head
  val plainRow = if (turnover) Some(Wire(Bool())) else None
  val plan = if (drain) Some(lanes.map(i => completion(i)(sampleRow))) else None
  val trainable = plan.map(_.map { entry =>
    val r = entry.result
    RegNext(r.inst(6, 0) === RiscvOpcodes.BRANCH && r.cause === Cause.none, false.B)
  })
  val (bank, done) = if (drain) {
    val snapshot = plan.get.map(entry => RegNext(entry))
    val stops = lanes.map(i => live(i)(sampleRow) && (!complete(i)(sampleRow) || terminal.get(i)(sampleRow)))
    plainRow.foreach(_ := lanes.map(i => live(i)(sampleRow)).reduce(_ || _) && !stops.reduce(_ || _))
    val eligible = lanes.map(i =>
      RegNext(live(i)(sampleRow) && complete(i)(sampleRow) && !stops.take(i).foldLeft(false.B)(_ || _), false.B))
    (snapshot, eligible)
  } else if (deep) {
    val advanced = if (retimed) RegNext(pop, false.B) else RegNext(head) =/= head
    val next = head + 1.U
    val rowsRead = lanes.map { i =>
      val here = RegNext(completion(i)(head))
      val ahead = RegNext(completion(i)(next))
      Mux(advanced, ahead, here)
    }
    val ready = lanes.map { i =>
      val here = RegNext(complete(i)(head), false.B)
      val ahead = RegNext(complete(i)(next), false.B)
      Mux(advanced, ahead, here)
    }
    (rowsRead, ready)
  } else {
    (lanes.map(i => completion(i)(head)), lanes.map(i => complete(i)(head)))
  }

  // Physical zero is permanently reserved. A destination becomes reusable
  // only when the instruction replacing it commits, even across multiple WAWs.
  val prf = RegInit(VecInit(Seq.fill(phys)(0.U(32.W))))
  val busy = RegInit(0.U(phys.W))
  def identityMap = VecInit((0 until 32).map(_.U(tagBits.W)))
  val speculative = RegInit(identityMap)
  val committed = RegInit(identityMap)
  val initial = ((BigInt(1) << 32) - 1).U(phys.W)
  val used = RegInit(initial)
  val free = RegInit(UInt(phys.W), ~initial)
  def bit(tag: UInt, enable: Bool): UInt = Mux(enable, UIntToOH(tag, phys), 0.U)

  // In-order commit. Stop on an incomplete operation, redirect, fault or
  // unavailable port. The prepared prefix also ends at its first memory op.
  // On a miss/fault, retire the legal prefix now and clean up next
  // cycle. No subsequent unit may commit or touch the external port
  // during cleanup. In-flight speculative work is then discarded.
  val recovering = if (drain) Some(RegInit(false.B)) else None
  val stopping = if (drain) Some(RegInit(false.B)) else None
  val cleanup = recovering.getOrElse(false.B) || stopping.getOrElse(false.B)
  val nextPromise = if (turnover) plainRow.get && !cleanup else false.B
  if (turnover) {
    promised := nextPromise
    when(promised) { assert(pop && !cleanup) }
  }
  val accept = Wire(lanesOf(Bool()))
  val fault = Wire(lanesOf(Bool()))
  // A resampled row excludes its accepted prefix. In sustained mode a
  // pop samples a different row, whose lane numbers start afresh.
  // Blocked transfers retain the same address, data and tag. A miss
  // invalidates even a prefetched successor, then the cleanup sample.
  val active = if (drain) {
    val discard = if (turnover) RegNext((pop && !promised) || cleanup, true.B)
                  else RegNext(pop || cleanup, true.B)
    val sampledRow = if (turnover) Some(RegNext(sampleRow)) else None
    lanes.map { i =>
      val sampled = RegNext(live(i)(sampleRow), false.B)
      val same = if (turnover) !promised else true.B
      val consumed = if (turnover) RegNext((accept(i) || fault(i)) && same, false.B)
                     else RegNext(accept(i) || fault(i), false.B)
      val valid = sampled && !consumed && !discard
      if (turnover) {
        when(valid) { assert(sampledRow.get === head && live(i)(head)) }
      }
      valid
    }
  } else lanes.map(i => live(i)(head))
  val sampledDone = if (drain) Some(lanes.map(i => RegNext(complete(i)(sampleRow), false.B))) else None
  val request = Wire(lanesOf(Bool()))
  val mem = Mux1H(request, bank.map(_.result))
  val forwarded = (request.asUInt & bits(bank.map(_.forwarded))).orR
  val readData = Access(io.mem, request.asUInt.orR && !forwarded, mem, io.byteWindow)
  val miss = Wire(lanesOf(Bool()))
  val conflict = Wire(lanesOf(Bool()))
  val records = Wire(lanesOf(new Commit))
  val newNames = Wire(lanesOf(UInt(phys.W)))
  val oldNames = Wire(lanesOf(UInt(phys.W)))
  val retiringLoads = Wire(lanesOf(UInt(phys.W)))
  val nextMap = WireDefault(committed)
  var prefix: Bool = true.B
  var seenMemory: Bool = false.B
  for (i <- lanes) {
    val b = bank(i)
    val r = b.result
    val candidate = if (drain) active(i) && done(i) else prefix && active(i) && done(i)
    val except = r.cause =/= Cause.none
    val portFree = if (drain) true.B else !seenMemory
    // Count a second completed memory operation behind this port user,
    // even when the prefix deliberately ends at the first transfer.
    conflict(i) := (if (drain) active(i) && sampledDone.get(i) && r.memory &&
      request.take(i).foldLeft(false.B)(_ || _) else candidate && r.memory && !portFree)
    request(i) := candidate && r.memory && portFree && !except
    val accessError = request(i) && !b.forwarded && io.mem.ready && io.mem.error
    fault(i) := (candidate && except) || accessError
    accept(i) := candidate && !except &&
      (!r.memory || (portFree && (b.forwarded || (io.mem.ready && !io.mem.error))))
    miss(i) := accept(i) && b.miss
    when(fault(i)) {
      if (!drain) halted := true.B
      trap.pc := r.pc
      trap.cause := Mux(except, r.cause, Mux(r.load, Cause.loadAccess, Cause.storeAccess))
      trap.tval := Mux(except, r.tval, r.data)
    }
    val rec = records(i)
    rec.valid := accept(i)
    rec.pc := r.pc
    rec.inst := r.inst
    rec.rd := r.rd
    rec.data := Mux(r.load && !b.forwarded, readData, b.value)
    rec.taken := r.taken
    val write = accept(i) && r.rd =/= 0.U
    newNames(i) := bit(b.dest, write)
    oldNames(i) := bit(b.old, write)
    when(write) { nextMap(r.rd) := b.dest }
    val portLoad = write && r.load && (if (drain) true.B else !b.forwarded)
    retiringLoads(i) := bit(b.dest, portLoad)
    if (!retimed) { when(portLoad) { prf(b.dest) := readData } }
    // An EX-corrected row already ends at the branch. Allow that row
    // to pop normally without initiating a second redirect at commit.
    if (retimed && !drain) {
      // Local stop conditions are independent of the grant to every
      // older lane. An earlier memory slot counts even when blocked.
      // In that case the older stop already excludes this entire suffix.
      val serviced = !r.memory || (!seenMemory && (b.forwarded || (io.mem.ready && !io.mem.error)))
      prefix = prefix && (!active(i) || (done(i) && !except && !b.miss && serviced))
      seenMemory = seenMemory || (active(i) && r.memory)
    } else if (!drain) {
      prefix = prefix && (!active(i) || (accept(i) && (early.B || !b.miss)))
      seenMemory = seenMemory || request(i)
    }
  }
  // Pack a partially retired row for the common Chapter 19 trace interface.
  val first = PriorityEncoder(bits(active))
  for (i <- lanes) {
    io.retire(i) := records(first + i.U)
    io.retire(i).valid := (first +& i.U) < width.U && records(first + i.U).valid
  }
  if (drain) {
    pop := lanes.map(i => accept(i) && !active.drop(i+1).foldLeft(false.B)(_ || _)).reduce(_ || _)
    assert(PopCount(request) <= 1.U)
    for (i <- lanes) {
      when(accept(i) || fault(i) || request(i)) {
        assert(complete(i)(head) && live(i)(head))
        for (j <- 0 until i) { assert(!live(j)(head) || accept(j)) }
      }
    }
  } else pop := count =/= 0.U && prefix
  if (drain) {
    recovering.get := miss.asUInt.orR
    stopping.get := fault.asUInt.orR
    when(stopping.get) { halted := true.B }
    when(cleanup) {
      assert(!io.mem.valid && !accept.asUInt.orR && !pop)
      assert(!fault.asUInt.orR && !miss.asUInt.orR)
    }
  }
  val commitRedirect = recovering.getOrElse(!early.B && miss.asUInt.orR)
  val fullFlush = if (drain) cleanup else commitRedirect || fault.asUInt.orR
  val repair = WireDefault(false.B)
  val cut = WireDefault(0.U(slotBits.W))
  val correctedPc = WireDefault(0.U(32.W))
  val redirect = commitRedirect || repair
  val flush = fullFlush || repair
  val restart = Mux1H(miss, bank.map(b =>
    Mux(b.result.taken, b.result.target, b.result.pc + 4.U)))
  val recoveryPc = if (early) correctedPc else if (drain) RegNext(restart) else restart

  // An execution redirect truncates a circular prefix, including the
  // redirecting instruction. A fault at the head always wins.
  val startSlot = slot(head, 0)
  def age(tag: UInt): UInt = tag - startSlot
  val prefixKeep = if (balanced) Some(Wire(UInt(entries.W))) else None
  def retain(tag: UInt): Bool =
    if (balanced) !fullFlush && (!repair || prefixKeep.get(tag))
    else if (early) !fullFlush && (!repair || age(tag) <= age(cut)) else !fullFlush
  val keep = lanes.map(i => bits(rowsRange.map(r => retain(slot(r.U(rowBits.W), i)))))
  val released = oldNames.reduce(_ | _)
  val usedNext = (used | newNames.reduce(_ | _)) & ~released
  committed := nextMap
  used := usedNext

  // Fetch and prediction. Direct jumps always predict taken. A 64-entry
  // bimodal table learns conditional branches at commit. JALR predicts +4.
  val counters = RegInit(VecInit(Seq.fill(64)(1.U(2.W))))
  val fPc = Reg(lanesOf(UInt(32.W)))
  val fWord = Reg(lanesOf(new FetchWord))
  val fTaken = Reg(lanesOf(Bool()))
  val fMask = RegInit(0.U(width.W))
  val d = Reg(lanesOf(new Decoded))
  val dMask = RegInit(0.U(width.W))
  val dispatch = Reg(lanesOf(new Renamed(p)))
  val dispatchMask = RegInit(0.U(width.W))
  val blockedRob = dispatchMask.orR && count === rows.U && !promised
  val push = dispatchMask.orR && !blockedRob && !flush
  if (turnover) {
    when(push && count === rows.U) {
      assert(tail === head && promised && pop)
      for (i <- lanes) {
        assert(!pending(i)(head) && (!live(i)(head) || accept(i)))
      }
    }
  }
  // A committed writer releases exactly one old name, including
  // same-packet WAWs. Count writers instead of reducing the 64-bit map
  // on the front-end enable path. Check against both maps every cycle.
  val returned = PopCount(lanes.map(i => accept(i) && bank(i).result.rd =/= 0.U))
  val running = if (drain) Some(RegInit(true.B)) else None
  val shortage = if (drain) Some(Wire(Bool())) else None
  val freeCount = if (retimed) {
    val capacity = phys - 32
    val credits = RegInit(capacity.U(log2Ceil(capacity + 1).W))
    val requested = PopCount(lanes.map(i => dMask(i) && d(i).op.writes))
    val debit = running.getOrElse(!blockedRob && credits >= width.U && !halted)
    val taken = Mux(debit, requested, 0.U)
    val returnedNow = if (drain) RegNext(returned, 0.U) else returned
    val next = credits + returnedNow - taken
    credits := Mux(fullFlush, capacity.U, next)
    shortage.foreach(_ := next < width.U)
    assert(credits === PopCount(free) && returned === PopCount(released))
    credits
  } else PopCount(free)
  val blockedPrf = dMask.orR && freeCount < width.U
  val permitted = !blockedRob && !blockedPrf && !halted
  val advance = running.getOrElse(permitted)
  if (drain) assert(advance === permitted)
  // Four serial priority encoders put physical allocation on the critical
  // path. DeepNyte reserves four candidates before the map lookup. Parallel
  // prefix scans find the first two set bits from either end of the list.
  // With at least four available names the two pairs cannot overlap.
  def firstTwo(mask: UInt): (UInt, UInt) = {
    def shift(x: UInt, n: Int) = (x << n)(phys - 1, 0)
    var one = mask
    var two = 0.U(phys.W)
    for (k <- 0 until tagBits) {
      val n = 1 << k
      two = two | shift(two, n) | (one & shift(one, n))
      one = one | shift(one, n)
    }
    val lower = shift(one, 1)
    (mask & ~lower, mask & lower & ~shift(two, 1))
  }
  val allocation = Wire(lanesOf(UInt(phys.W)))
  val (renameOps, renameMask, choices) = if (deep) {
    val (lo, lo2) = firstTwo(free)
    val (hi, hi2) = firstTwo(Reverse(free))
    val candidates = VecInit(Seq(lo, Reverse(hi), lo2, Reverse(hi2)))
    val reserved = Reg(lanesOf(UInt(phys.W)))
    val mask = RegInit(0.U(width.W))
    val payload = RegEnable(d, advance)
    for (i <- lanes) {
      val take = advance && !flush && dMask(i) && d(i).op.writes
      allocation(i) := Mux(take, candidates(i), 0.U)
      when(take) { assert(PopCount(candidates(i)) === 1.U) }
    }
    when(advance) {
      reserved := candidates
      mask := dMask
    }
    when(flush) { mask := 0.U }
    (payload, mask, reserved)
  } else {
    val candidates = Wire(lanesOf(UInt(phys.W)))
    var available: UInt = free
    for (i <- lanes) {
      val choice = PriorityEncoderOH(available)
      available = available & ~choice
      candidates(i) := choice
      allocation(i) := Mux(advance && !flush && dMask(i) && d(i).op.writes, choice, 0.U)
    }
    (d, dMask, candidates)
  }

  if (drain) {
    // Predict the exact next stall from local capacity changes. The
    // registered decision drives payload enables. A simultaneous pop
    // and push into a full ROB leaves it full. Only a registered
    // promise may authorize the *next* such exchange.
    val nextFull = if (turnover) Mux(count === rows.U, !pop || push,
      count === (rows-1).U && push && !pop)
    else !pop && (count === rows.U || (count === (rows-1).U && push))
    val nextDispatch = Mux(advance, renameMask.orR, dispatchMask.orR && !push)
    val nextDecode = Mux(advance, fMask(0), dMask.orR)
    val stall = (nextFull && nextDispatch && !nextPromise) || (nextDecode && shortage.get)
    running.get := !halted && !stopping.get && (cleanup || !stall)
  }

  val predict = Wire(lanesOf(Bool()))
  val fetchMask = Wire(lanesOf(Bool()))
  val target = Wire(lanesOf(UInt(32.W)))
  var sequential: Bool = true.B
  for (i <- lanes) {
    val addr = pc + (4 * i).U
    // Predict from the registered packet. A predicted transfer discards
    // one sequential fetch. Keep counters and the update point unchanged.
    val inst = io.fetch(i).inst
    val jal = inst(6, 0) === RiscvOpcodes.JAL
    val branch = inst(6, 0) === RiscvOpcodes.BRANCH
    fetchMask(i) := sequential
    val prediction = if (drain) {
      // Rotate the lookup wiring by a constant lane displacement.
      // No lane waits for a PC increment before reading its counter.
      // Express the rotation as a balanced indexed read. Reducing
      // all 64 masked bits produced a serial OR chain in the mapper.
      val banks = VecInit((0 until 8).map { j =>
        VecInit((0 until 8).map(k => counters((8*j + k + i) % 64)(1)))(pc(4, 2))
      })
      val prediction = banks(pc(7, 5))
      assert(prediction === counters(addr(7, 2))(1))
      prediction
    } else counters(addr(7, 2))(1)
    val direction = jal || (branch && prediction)
    val displacement = Mux(jal, RiscvImmGen.immJ(inst), RiscvImmGen.immB(inst))
    if (drain) {
      // Sample each lane's prediction and immediate in IF. Prioritize
      // the lanes only after the counter read. No counter retraining.
      // Fold the fixed lane displacement into a carry-save pair.
      // IF forms four partial sums. Decode resolves their byte carries
      // and selects the predicted target without a second 32-bit add.
      val bias = (4 * i).U(32.W)
      val left = pc ^ displacement ^ bias
      val right = (((pc & displacement) | ((pc | displacement) & bias)) << 1)(31, 0)
      val pieces = Wire(Vec(4, UInt(8.W)))
      var carry: Bool = false.B
      for (k <- 0 until 4) {
        val a = left(8*k+7, 8*k)
        val b = right(8*k+7, 8*k)
        val zero = RegEnable(a +& b, advance)
        val one = RegEnable((Cat(a, true.B) +& Cat(b, true.B))(9, 1), advance)
        val chosen = Mux(carry, one, zero)
        pieces(k) := chosen(7, 0)
        carry = chosen(8)
      }
      predict(i) := sequential && fMask(i) && fTaken(i)
      target(i) := pieces.asUInt
      val word = fWord(i).inst
      val disp = Mux(word(6, 0) === RiscvOpcodes.JAL, RiscvImmGen.immJ(word), RiscvImmGen.immB(word))
      when(fMask(i)) { assert(target(i) === fPc(i) + disp) }
    } else {
      predict(i) := sequential && direction
      target(i) := addr + displacement
    }
    sequential = sequential && !predict(i)
    val r = records(i)
    val idx = r.pc(7, 2)
    val cnt = counters(idx)
    when(!drain.B && accept(i) && r.inst(6, 0) === RiscvOpcodes.BRANCH) {
      counters(idx) := Mux(r.taken, Mux(cnt.andR, cnt, cnt + 1.U), Mux(cnt.orR, cnt - 1.U, cnt))
    }
    val decoded = Scalar.decode(fPc(i), fWord(i))
    if (multiply.isDefined) {
      // The public decoder already assigns the register sources, destination
      // and AluOp. Relax the RV32I legality check only for a fetched product.
      when(isProduct(fWord(i).inst) && !fWord(i).error) { decoded.cause := Cause.none }
    }
    when(advance) {
      fPc(i) := addr
      fWord(i) := io.fetch(i)
      fTaken(i) := (if (drain) direction else predict(i))
      d(i).op := decoded
      d(i).predicted := (if (drain) predict(i) else fTaken(i))
    }
  }
  if (drain) {
    // One row spans at most four distinct counter indices. Compute
    // saturating successors in place instead of reading the table
    // through four 64:1 muxes and broadcasting the result back.
    val train = lanes.map { i =>
      val enable = active(i) && done(i) && trainable.get(i)
      assert(enable === (accept(i) && records(i).inst(6, 0) === RiscvOpcodes.BRANCH))
      enable
    }
    for (j <- 0 until 64) {
      val update = lanes.map(i => train(i) && records(i).pc(7, 2) === j.U)
      val cnt = counters(j)
      val taken = Mux1H(update, records.map(_.taken))
      when(update.reduce(_ || _)) {
        counters(j) := Mux(taken, Mux(cnt.andR, cnt, cnt + 1.U), Mux(cnt.orR, cnt - 1.U, cnt))
      }
      assert(PopCount(update) <= 1.U)
    }
  }
  when(advance) {
    pc := Mux(sequential, pc + (4 * width).U, Mux1H(predict, target))
    if (drain) {
      fMask := Fill(width, sequential)
      dMask := fMask & fetchMask.asUInt
    } else {
      fMask := fetchMask.asUInt
      dMask := fMask
    }
    dispatchMask := renameMask
  }.elsewhen(push) { dispatchMask := 0.U }
  when(flush) {
    pc := recoveryPc
    fMask := 0.U
    dMask := 0.U
    dispatchMask := 0.U
  }

  // Rename in lane order. Bypass earlier allocations to all three lookups,
  // including the superseded name saved for commit.
  val renamed = Wire(lanesOf(new Renamed(p)))
  for (i <- lanes) {
    val op = renameOps(i).op
    val u = renamed(i)
    val choice = choices(i)
    val allocate = renameMask(i) && op.writes && advance && !flush
    def lookup(reg: UInt): UInt =
      (0 until i).foldLeft(speculative(reg)) { (old, j) =>
        Mux(renameMask(j) && renameOps(j).op.writes && renameOps(j).op.dec.rd === reg, renamed(j).dest, old)
      }
    u.decoded := renameOps(i)
    u.a := Mux(op.useA, lookup(op.dec.rs1), 0.U)
    u.b := Mux(op.useB, lookup(op.dec.rs2), 0.U)
    u.old := lookup(op.dec.rd)
    u.dest := Mux(op.writes, OHToUInt(choice), 0.U)
    when(allocate) { speculative(op.dec.rd) := u.dest }
  }
  when(advance) { dispatch := renamed }
  val allocated = allocation.reduce(_ | _)
  // Return old names and credits together, after commitment. Cleanup
  // restores ownership from the committed map and cancels pending returns.
  val availableAgain = if (drain) RegNext(released, 0.U(phys.W)) else released
  free := (free & ~allocated) | availableAgain
  when(fullFlush) {
    speculative := (if (drain) committed else nextMap)
    free := (if (drain) ~used else ~usedNext)
  }

  // Dispatch records the exact youngest preceding store, even if its
  // address isn't known yet. No load may forward from a more distant alias.
  val lastStore = RegInit(0.U(slotBits.W))
  var previous: UInt = lastStore
  val scheduled = Wire(lanesOf(new Scheduled(p)))
  val issue = Wire(lanesOf(Bool()))
  val skipped = Wire(lanesOf(Bool()))
  val contended = Wire(lanesOf(Bool()))
  val atWb = Reg(lanesOf(new Scheduled(p)))
  val results = Reg(lanesOf(new Result))
  val wbValid = RegInit(VecInit(lanes.map(_ => false.B)))
  val woken = Wire(lanesOf(UInt(phys.W)))
  // Packed slot order is (row, packet lane). Entries before the circular
  // head are younger than every live entry at or after it.
  def oldest(mask: UInt, start: UInt): UInt = {
    val suffix = mask & (~0.U(mask.getWidth.W) << start)(mask.getWidth - 1, 0)
    PriorityEncoder(Mux(suffix.orR, suffix, mask))
  }
  val queues = lanes.map(_ => Mem(rows, new Scheduled(p)))
  val ready = Wire(lanesOf(UInt(rows.W)))
  // A local multiplier takes more stages than the ordinary ALU. Reserve
  // exactly its future WB slot in this lane. Dense products can still
  // issue on consecutive edges. A short operation cannot collide with one.
  val laneLaunch = if (localProducts) Some(Wire(lanesOf(Bool()))) else None
  // Link only an adjacent, valid low MUL and ADD in one renamed
  // packet. The ADD retains its own physical name and ROB entry.
  val linkReady = compound.map(_ => Wire(lanesOf(UInt(rows.W))))
  val selectedLink = compound.map(_ => Wire(lanesOf(Bool())))
  val productRows = if (localProducts) Some(Wire(lanesOf(UInt(rows.W)))) else None
  def advanceValid(en: Bool): Bool = RegNext(en && !cleanup, false.B)

  for (i <- lanes) {
    val queue = queues(i)
    val srcA = Reg(Vec(rows, UInt(tagBits.W)))
    val srcB = Reg(Vec(rows, UInt(tagBits.W)))
    val insert = push && dispatchMask(i)
    val put = Wire(new Scheduled(p))
    put.u := dispatch(i)
    put.row := tail
    put.origin.foreach(_ := i.U)
    put.precedingStore := previous
    if (compound.isDefined) {
      put.paired.get := false.B
      put.useB.get := false.B
      linkReady.get(i) := 0.U
      if (i > 0) {
        val prev = dispatch(i-1)
        val m = prev.decoded.op
        val a = put.u.decoded.op
        val fromA = put.u.a === prev.dest
        val fromB = put.u.b === prev.dest
        val matchPair = dispatchMask(i-1) && m.cause === Cause.none && a.cause === Cause.none &&
          m.writes && a.writes && isProduct(m.inst) && m.inst(14,12) === 0.U &&
          a.inst(6,0) === RiscvOpcodes.OP && a.inst(31,25) === 0.U &&
          a.inst(14,12) === 0.U && (fromA ^ fromB)
        put.useB.get := fromA
        val link = Reg(Vec(rows, Bool()))
        val other = Reg(Vec(rows, UInt(tagBits.W)))
        when(insert) {
          link(tail) := matchPair
          other(tail) := Mux(fromA, put.u.b, put.u.a)
          when(matchPair) { assert(a.pc === m.pc + 4.U) }
        }
        val partner = pending(i) & pending(i-1)
        val readyThird = bits(rowsRange.map(j => link(j) && !busy(other(j))))
        linkReady.get(i) := partner & RegNext(readyThird & partner, 0.U(rows.W))
      }
    }
    val candidate = if (retimed) dispatchMask(i) else insert
    previous = Mux(candidate && dispatch(i).decoded.op.c.memWrite, slot(tail, i), previous)
    // With spare capacity the tail points to an unused row. Only
    // dispatch may validate the speculative payload. In a full queue
    // the old head has already been captured and must retire on this
    // edge before the new tail can replace it.
    when(if (drain) count =/= rows.U || (promised && push) else insert) {
      queue(tail) := put
      srcA(tail) := put.u.a
      srcB(tail) := put.u.b
    }

    val awake = pending(i) & bits(rowsRange.map(j => !busy(srcA(j)) && !busy(srcB(j))))
    // A sampled grant candidate must still be pending. A row whose
    // pending bit fell cannot be reallocated until after retirement.
    if (localProducts) {
      val sampled = pending(i) & RegNext(awake, 0.U(rows.W))
      val products = Reg(Vec(rows, Bool()))
      when(insert) { products(tail) := isProduct(put.u.decoded.op.inst) }
      productRows.get(i) := products.asUInt
      val reserved = Seq.iterate(laneLaunch.get(i), laneStages - 1)(advanceValid).last
      ready(i) := sampled & Mux(reserved, products.asUInt, ~0.U(rows.W))
    } else ready(i) := (if (drain) pending(i) & RegNext(awake, 0.U(rows.W)) else awake)
    contended(i) := PopCount(ready(i)) > 1.U
  }
  val granted = Wire(lanesOf(UInt(rows.W)))
  if (drain) {
    // Keep a local thermometer code for circular priority. Both
    // searches run in parallel and a single one-hot grant reads data.
    val suffix = RegInit(UInt(rows.W), ~0.U(rows.W))
    when(pop) { suffix := Mux(suffix(rows-2), (suffix << 1)(rows-1, 0), ~0.U(rows.W)) }
    when(cleanup) { suffix := ~0.U(rows.W) }
    assert(suffix === (~0.U(rows.W) << head)(rows-1, 0))
    def select(mask: UInt): UInt = {
      val upper = mask & suffix
      Mux(upper.orR, PriorityEncoderOH(upper), PriorityEncoderOH(mask))
    }
    // Each bank nominates its oldest ready operation. Only products contend
    // for the shared unit. A denied nominee stays pending. Rotate priority
    // past the winning bank so a long stream cannot starve another bank.
    val requests = sharedProduct.map(_ => Wire(lanesOf(Bool())))
    val winner = requests.map { req =>
      val priority = RegInit(UInt(width.W), ~0.U(width.W))
      val prioritized = req.asUInt & priority
      val grant = PriorityEncoderOH(Mux(prioritized.orR, prioritized, req.asUInt))
      when(req.asUInt.orR) { priority := ~(grant | (grant - 1.U)) }
      when(cleanup) { priority := ~0.U(width.W) }
      assert(PopCount(grant) <= 1.U)
      grant
    }
    for (i <- lanes) {
      // Never delay the producer for its third input. If the next
      // bank is idle, the producer's one-hot grant may also read its
      // adjacent ADD. Otherwise leave the ADD for normal issue.
      val join = if (compound.isDefined && i > 0) {
        val grant = select(ready(i-1))
        Mux(!ready(i).orR && !cleanup, grant & linkReady.get(i), 0.U(rows.W))
      } else 0.U(rows.W)
      val coupled = join.orR
      val one = if (compound.isDefined) select(ready(i)) | join else select(ready(i))
      val candidate = (ready(i).orR && !cleanup) || coupled
      requests.foreach(_(i) := candidate && isProduct(scheduled(i).u.decoded.op.inst))
      issue(i) := requests.map(r => candidate && (!r(i) || winner.get(i))).getOrElse(candidate)
      scheduled(i) := Mux1H(one, rowsRange.map(j => queues(i)(j.U(rowBits.W))))
      selectedLink.foreach(_(i) := coupled)
      scheduled(i).paired.foreach(_ := coupled)
      if (compound.isDefined && i > 0) {
        when(coupled) {
          assert(issue(i-1) && !scheduled(i-1).paired.get)
          assert(scheduled(i-1).row === scheduled(i).row)
          assert(isProduct(scheduled(i-1).u.decoded.op.inst))
          assert(scheduled(i).u.decoded.op.pc === scheduled(i-1).u.decoded.op.pc + 4.U)
        }
      }
      skipped(i) := issue(i) && one =/= select(pending(i))
      granted(i) := (if (sharedProduct.isDefined) Mux(issue(i), one, 0.U) else one)
      if (localProducts) {
        laneLaunch.get(i) := candidate && ((one & productRows.get(i)).orR || coupled)
        when(candidate) {
          assert(laneLaunch.get(i) === (isProduct(scheduled(i).u.decoded.op.inst) || coupled))
        }
      }
      when(issue(i)) {
        assert(PopCount(one) === 1.U && (coupled || scheduled(i).row === oldest(ready(i), head)))
      }
    }
  } else if (unified) {
    // Both ports can read either queue, including two different rows
    // from the same queue. Remove the first grant before choosing again.
    def interleave(m: Vec[UInt]) = bits(rowsRange.flatMap(r => lanes.map(i => m(i)(r))))
    var eligible = interleave(ready)
    var waiting = interleave(pending)
    val start = slot(head, 0)
    for (i <- lanes) {
      val chosen = oldest(eligible, start)
      val row = chosen(slotBits - 1, 1)
      issue(i) := eligible.orR && !flush
      scheduled(i) := Mux(chosen(0), queues(1)(row), queues(0)(row))
      skipped(i) := issue(i) && chosen =/= oldest(waiting, start)
      val pick = Mux(issue(i), UIntToOH(chosen, entries), 0.U)
      eligible = eligible & ~pick
      waiting = waiting & ~pick
    }
    val picks = interleave(pending) & ~waiting
    for (i <- lanes) granted(i) := bits(rowsRange.map(r => picks(r * width + i)))
    assert(!issue(1) || location(scheduled(0), 0) =/= location(scheduled(1), 1))
  } else {
    for (i <- lanes) {
      val chosen = oldest(ready(i), head)
      issue(i) := ready(i).orR && !flush
      scheduled(i) := queues(i)(chosen)
      skipped(i) := issue(i) && chosen =/= oldest(pending(i), head)
      granted(i) := Mux(issue(i), UIntToOH(chosen, rows), 0.U)
    }
  }
  control.foreach { e =>
    // Same-bank pressure is observable even when both grants can use it.
    e.excessReady := PopCount(ready.asUInt) > width.U
    e.imbalanced := !flush && contended.asUInt.orR && !ready.map(_.orR).reduce(_ && _)
    e.sameBank.foreach(_ := issue.asUInt.andR &&
      location(scheduled(0), 0)(0) === location(scheduled(1), 1)(0))
    e.retiringMiss := miss.asUInt.orR
    if (unified) assert(flush || PopCount(issue) === Mux(e.excessReady, width.U, PopCount(ready.asUInt)))
  }

  val ex = Wire(lanesOf(new Scheduled(p)))
  val exResult = Wire(lanesOf(new Result))
  val exValid = Wire(lanesOf(Bool()))
  val prefixes = if (balanced) Some(Wire(lanesOf(UInt(entries.W)))) else None
  val fastFault = if (balanced) Some(Wire(lanesOf(Bool()))) else None
  val fastMiss = if (balanced) Some(Wire(lanesOf(Bool()))) else None
  val wbLive = lanes.map(i => wbValid(i) && retain(location(atWb(i), i)))
  val survivors = Wire(lanesOf(UInt(rows.W)))
  // A product read on the edge of its write must see the new value.
  // Physical names, not architectural rd, distinguish competing WAWs.
  val bypassProduct = if (localProducts) Some(Wire(lanesOf(Bool()))) else None
  val laneWake = if (localProducts) Some(Wire(lanesOf(UInt(phys.W)))) else None
  def operand(tag: UInt): UInt = if (!localProducts) prf(tag) else {
    val hits = lanes.map(j => bypassProduct.get(j) && atWb(j).u.dest === tag)
    assert(PopCount(hits) <= 1.U)
    Mux(hits.reduce(_ || _), Mux1H(hits, results.map(_.data)), prf(tag))
  }
  val addends = compound.map(_ => Wire(Vec(width-1, UInt(32.W))))
  val pairedSums = compound.map(_ => Wire(Vec(width-1, UInt(32.W))))
  def paired(u: Scheduled): Bool = u.paired.getOrElse(false.B)
  val announce = if (drain) Some(Wire(lanesOf(UInt(phys.W)))) else None
  // Only operand data are shared. Preserve the original per-bank valid,
  // row, destination and exception pipeline, including all cleanup kills.
  val mulPorts = sharedProduct.map(_ => Wire(lanesOf(Bool())))
  val mulArgs = sharedProduct.map(_ => Wire(lanesOf(UInt(69.W))))
  val product = sharedProduct.map { pipeline =>
    val chosen = RegNext(Mux1H(mulPorts.get, mulArgs.get))
    assert(PopCount(mulPorts.get) <= 1.U)
    pipeline(chosen(68, 37), chosen(36, 5), chosen(4, 0))
  }
  for (i <- lanes) {
    events.issuePc(i) := scheduled(i).u.decoded.op.pc
    // Register read, execute and writeback use independent valid bits.
    val read = if (drain) RegNext(scheduled(i)) else RegEnable(scheduled(i), issue(i))
    val reading = RegNext(issue(i), false.B)
    val x = RegEnable(read, reading)
    val a = RegEnable(operand(read.u.a), reading)
    val b = RegEnable(operand(read.u.b), reading)
    val executing = RegNext(reading && retain(location(read, i)), false.B)
    if (sharedProduct.isDefined) {
      mulPorts.get(i) := reading && isProduct(read.u.decoded.op.inst)
      mulArgs.get(i) := Cat(prf(read.u.a), prf(read.u.b), read.u.decoded.op.c.aluOp)
    }
    // Carry the schedule tag through both arithmetic halves. A stale
    // partial result cannot survive recovery and target a reused ROB row.
    val (finishOp, finishing, result) = if (drain) {
      // A fixed-latency ALU instruction can promise its WB value two
      // edges in advance. During EX2 sample readiness, during WB grant,
      // then read the file after the physical write. Loads never promise.
      val op = x.u.decoded.op
      if (!localProducts) {
        announce.get(i) := bit(x.u.dest, executing && op.writes && !op.c.memRead && !cleanup)
      }
      val partial = RegNext(SlicedExecute.start(op, a, b))
      val atFinish = RegNext(x)
      val valid = RegNext(executing && !cleanup, false.B)
      if (localProducts) {
        val normal = executing && op.writes && !op.c.memRead && !cleanup
        // iterate includes x at index 0, then one tag register per
        // internal data cut. The common WB capture completes M4.
        // A linked ADD uses its own RR and WB capacity but borrows the
        // previous bank's partial product. Both tags follow the long pipe.
        val isMul = isProduct(op.inst) || paired(x)
        val tags = Seq.iterate(x, laneStages)(u => RegNext(u))
        val active = Seq.iterate(executing && isMul, laneStages)(advanceValid)
        val short = valid && !isProduct(atFinish.u.decoded.op.inst) && !paired(atFinish)
        val long = active.last
        assert(!(short && long))
        // The registered product first becomes visible in WB. Promise
        // operands three edges earlier: sample, grant, then RR with bypass.
        // A simultaneous ALU promise is an independent mask. The ordinary
        // two-edge announcement remains the exact WB-port assertion below.
        def promise(k: Int): UInt = {
          val u = tags(k).u
          bit(u.dest, active(k) && u.decoded.op.writes && !cleanup)
        }
        val alu = bit(x.u.dest, normal && !isMul)
        laneWake.get(i) := alu | promise(laneStages - 3)
        announce.get(i) := alu | promise(laneStages - 2)
        val late = tags.last.u.decoded.op
        val value = WireDefault(0.U.asTypeOf(new Result))
        value.pc := late.pc
        value.inst := late.inst
        value.rd := Mux(late.writes, late.dec.rd, 0.U)
        if (compound.isEmpty) {
          // Preserve the original elaboration and timing endpoints of the controls.
          value.data := multiply.get(a, b, op.inst(13, 12))
        } else {
          val lowOrHigh = if (i < width - 1) {
            val (mul, sum) = compound.get(a, b, op.inst(13, 12), addends.get(i))
            pairedSums.get(i) := sum
            mul
          } else multiply.get(a, b, op.inst(13, 12))
          if (i > 0) {
            addends.get(i-1) := Mux(x.useB.get, b, a)
            value.data := Mux(paired(tags.last), pairedSums.get(i-1), lowOrHigh)
            when(long && paired(tags.last)) {
              assert(exValid(i-1) && ex(i-1).row === tags.last.row)
              assert(exResult(i-1).inst(31,25) === 1.U && exResult(i-1).inst(14,12) === 0.U)
            }
          } else value.data := lowOrHigh
        }
        value.cause := late.cause
        value.tval := late.pc
        bypassProduct.get(i) := RegNext(long && late.writes && !cleanup, false.B)
        when(bypassProduct.get(i)) {
          assert(wbValid(i) && (isProduct(atWb(i).u.decoded.op.inst) || paired(atWb(i))) && atWb(i).u.dest.orR)
        }
        (Mux(long, tags.last, atFinish), short || long,
          Mux(long, value, SlicedExecute.finish(partial, io.byteWindow)))
      } else if (multiply.isEmpty) {
        (atFinish, valid, SlicedExecute.finish(partial, io.byteWindow))
      } else {
        val value = SlicedExecute.finish(partial, io.byteWindow)
        // Select at EX2 before both completion and the PRF write. No second
        // completion or independent product wakeup can outlive a squash.
        when(isProduct(atFinish.u.decoded.op.inst)) { value.data := product.get }
        (atFinish, valid, value)
      }
    } else (x, executing, Scalar.execute(x.u.decoded.op, a, b, io.byteWindow, parallel = retimed))
    if (balanced) {
      // Form the inclusive circular prefix in register read. Retirement
      // can remove its oldest row at the edge, but cannot pass this op.
      // A full ROB never allocates the retiring row on that edge.
      val limit = age(location(read, i))
      val prefix = bits((0 until entries).map(k => age(k.U(slotBits.W)) <= limit))
      prefixes.get(i) := RegEnable(prefix, reading)
      val rr = read.u.decoded.op
      val badDirect = RegEnable((rr.pc(1, 0) + rr.dec.imm(1, 0))(1), reading)
      val indirect = RegEnable(rr.inst(6, 0) === RiscvOpcodes.JALR, reading)
      val decodedFault = RegEnable(rr.cause =/= Cause.none, reading)

      // Resolve branch direction and alignment in parallel with the ALU.
      // JALR clears bit zero. The data port can opt into byte windows.
      val op = x.u.decoded.op
      val f = op.inst(14, 12)
      val compare = Mux(f(2), Mux(f(1), a < b, a.asSInt < b.asSInt), a === b)
      val taken = op.c.jump || (op.c.branch && (compare ^ f(0)))
      val low = a(1, 0) + op.dec.imm(1, 0)
      val badTarget = taken && Mux(indirect, low(1), badDirect)
      val badData = op.memory && !io.byteWindow && Mux(f(1), low.orR, f(0) && low(0))
      val error = decodedFault || badTarget || badData
      fastFault.get(i) := error
      fastMiss.get(i) := !error && (x.u.decoded.predicted =/= taken)
      when(executing) {
        assert(error === (result.cause =/= Cause.none))
        assert(error || taken === result.taken)
      }
    }
    ex(i) := finishOp
    exResult(i) := result
    exValid(i) := finishing
    wbValid(i) := finishing && retain(location(finishOp, i))
    when(finishing) {
      results(i) := result
      atWb(i) := finishOp
    }
    val added = Mux(push && dispatchMask(i), UIntToOH(tail, rows), 0.U)
    val removed = Mux(accept(i), UIntToOH(head, rows), 0.U)
    // Write both results to their original slots, including two writes
    // into the same completion bank. The rows are necessarily distinct.
    val finished = lanes.map { j =>
      val home = atWb(j).origin.map(_ === i.U).getOrElse((i == j).B)
      Mux(wbLive(j) && home, UIntToOH(atWb(j).row, rows), 0.U(rows.W))
    }.reduce(_ | _)
    survivors(i) := live(i) & ~removed & keep(i)
    live(i) := survivors(i) | added
    pending(i) := (pending(i) & ~granted(i) & keep(i)) | added
    complete(i) := (complete(i) & ~removed & keep(i)) | finished
    assert((pending(i) & ~live(i)) === 0.U && (complete(i) & ~live(i)) === 0.U)
    assert((finished & ~live(i)) === 0.U)
  }
  if (retimed) { when(push) { lastStore := previous } } else { lastStore := previous }

  // ROB-resident load/store queue. Two safe sources are the store holding
  // the external port or an earlier store completing in the same row.
  // Both require the nearest older store tag, identical start address
  // and full coverage. All other loads wait for ordered port service.
  val writeData = if (retimed) Some(Wire(lanesOf(UInt(32.W)))) else None
  val portTag = Mux1H(request, lanes.map(i => slot(head, i)))
  for (i <- lanes) {
    val w = atWb(i)
    val r = results(i)
    val same = (0 until i).map { j =>
      (if (drain) wbValid(j) else wbLive(j)) && results(j).store && results(j).cause === Cause.none &&
        atWb(j).row === w.row && w.precedingStore === location(atWb(j), j)
    }
    val (hit, store) = if (drain) {
      // A port store held over an edge is still the oldest access.
      // Compare against that registered copy or a same-row producer.
      // A store accepted on its first cycle needs no additional bypass.
      val held = RegNext(io.mem.valid && !io.mem.ready && mem.store, false.B)
      val prior = RegNext(mem)
      val tag = RegNext(portTag)
      when(held) {
        assert(io.mem.valid && mem.store && portTag === tag && prior.asUInt === mem.asUInt)
      }
      val sources = prior +: (0 until i).map(j => results(j))
      val eligible = (held && tag === w.precedingStore) +: same
      val matches = eligible.zip(sources).map { case (ok, source) =>
        ok && source.data === r.data && source.inst(13, 12) >= r.inst(13, 12)
      }
      when(wbLive(i) && r.load) { assert(PopCount(matches) <= 1.U) }
      (r.load && matches.reduce(_ || _), Mux1H(matches, sources.map(_.storeData)))
    } else if (retimed) {
      // Compare each candidate in parallel with arbitration. The late
      // port grant qualifies a match, never a second address comparison.
      val ports = lanes.map(j => request(j) && bank(j).result.store &&
        w.precedingStore === slot(head, j))
      val sources = bank.map(_.result) ++ (0 until i).map(j => results(j))
      val matches = (ports ++ same).zip(sources).map { case (eligible, source) =>
        eligible && source.data === r.data && source.inst(13, 12) >= r.inst(13, 12)
      }
      when(wbLive(i) && r.load) { assert(PopCount(matches) <= 1.U) }
      (r.load && matches.reduce(_ || _), Mux1H(matches, sources.map(_.storeData)))
    } else {
      val port = io.mem.valid && mem.store && w.precedingStore === portTag
      val source = Mux1H(port +: same, mem +: (0 until i).map(j => results(j)))
      val matches = (port +: same).reduce(_ || _) &&
        source.data === r.data && source.inst(13, 12) >= r.inst(13, 12)
      (r.load && matches, source.storeData)
    }
    val signed = !r.inst(14)
    val extract = MuxLookup(r.inst(13, 12), store)(Seq(
      0.U -> Cat(Fill(24, signed && store(7)), store(7, 0)),
      1.U -> Cat(Fill(16, signed && store(15)), store(15, 0))))
    val entry = Wire(new Completion(p))
    entry.result := r
    entry.paired.foreach(_ := paired(w))
    entry.dest := w.u.dest
    entry.old := w.u.old
    entry.miss := w.u.decoded.predicted =/= r.taken
    entry.forwarded := hit
    entry.value := Mux(hit, extract, r.data)
    val write = wbLive(i) && r.rd =/= 0.U && (!r.load || hit)
    if (unified) {
      for (j <- lanes) {
        when(wbLive(i) && w.origin.get === j.U) { completion(j)(w.row) := entry }
      }
    } else {
      // During cleanup only the inert payload can change. No valid
      // bit, physical write, wakeup, store or retirement can escape.
      // Reuse requires a fresh write of the payload and its done bit.
      when(if (drain) wbValid(i) else wbLive(i)) { completion(i)(w.row) := entry }
    }
    if (drain) {
      when(wbLive(i)) { terminal.get(i)(w.row) := r.memory || entry.miss || r.cause =/= Cause.none }
    }
    if (retimed) writeData.get(i) := entry.value
    else { when(write) { prf(w.u.dest) := entry.value } }
    woken(i) := bit(w.u.dest, if (drain) write && !r.load else write)
  }
  if (drain) {
    val loads = retiringLoads.reduce(_ | _)
    val loadValue = Mux(forwarded, Mux1H(request, bank.map(_.value)), readData)
    val enables = woken.toSeq :+ RegNext(loads, 0.U(phys.W))
    val data = results.map(_.data).toSeq :+ RegNext(loadValue)
    // Unresolved promises are canceled by cleanup. Check the exact mask
    // at WB, including simultaneous four-lane writes and back-to-back WAWs.
    val due = RegNext(announce.get.asUInt, 0.U)
    val expected = RegNext(Mux(cleanup, 0.U, due), 0.U)
    when(!cleanup) { assert(expected === woken.asUInt) }
    for (q <- 1 until phys) {
      val writers = enables.map(_(q))
      assert(PopCount(writers) <= 1.U)
      when(writers.reduce(_ || _)) { prf(q) := Mux1H(writers, data) }
    }
  } else if (retimed) {
    // Wake at WB, grant in the following cycle, read one cycle later.
    // The physical write at the grant edge is visible to that read.
    // Capture a retiring external load independently: it can commit
    // before a younger redirect or fault on the same edge.
    val masks = woken.toSeq :+ retiringLoads.reduce(_ | _)
    val values = writeData.get.toSeq :+ readData
    val enables = masks.map(m => RegNext(m, 0.U(phys.W)))
    val data = values.map(v => RegNext(v))
    for (q <- 1 until phys) {
      val writers = enables.map(_(q))
      assert(PopCount(writers) <= 1.U)
      when(writers.reduce(_ || _)) { prf(q) := Mux1H(writers, data) }
    }
  }
  val wake = laneWake.orElse(announce).getOrElse(woken).reduce(_ | _) | retiringLoads.reduce(_ | _)
  busy := Mux(fullFlush, 0.U, (busy & ~wake) | allocated)
  when(push) { tail := tail + 1.U }
  when(pop) { head := head + 1.U }
  when(push =/= pop) { count := Mux(push, count + 1.U, count - 1.U) }
  when(fullFlush) {
    head := 0.U
    tail := 0.U
    count := 0.U
    lastStore := 0.U
  }

  if (early) {
    // Among simultaneous faults and misses, only the oldest may redirect.
    // Keep a discovered exception as a barrier until it traps or an older
    // misprediction squashes it. An unresolved older branch may still win
    // on a later cycle. No branch trains the predictor until retirement.
    val known = RegInit(0.U(entries.W))
    val tags = lanes.map(i => location(ex(i), i))
    def positions(qualify: Int => Bool): UInt = lanes.map { i =>
      Mux(exValid(i) && qualify(i), UIntToOH(tags(i), entries), 0.U(entries.W))
    }.reduce(_ | _)
    val errors = known | positions(i => exResult(i).cause =/= Cause.none)
    val misses = positions(i => exResult(i).cause === Cause.none &&
      ex(i).u.decoded.predicted =/= exResult(i).taken)
    val reference = oldest(errors | misses, startSlot)
    val winner = if (balanced) {
      // Unified select grants in age order. A port-zero exception or
      // miss takes precedence even if an older known fault blocks it.
      val masks = prefixes.get
      val first = exValid(0) && (fastFault.get(0) || fastMiss.get(0))
      val selected = lanes.map { i =>
        val barrier = (known & masks(i)).orR || (if (i == 0) false.B else first)
        !fullFlush && exValid(i) && fastMiss.get(i) && !barrier
      }
      cut := Mux1H(selected, tags)
      prefixKeep.get := Mux1H(selected, masks.toSeq)
      repair := selected.reduce(_ || _)

      // Cross-check against the original serial arbitration in simulation.
      when(exValid.asUInt.andR) { assert(age(tags(0)) < age(tags(1))) }
      assert(repair === (!fullFlush && misses(reference)))
      when(repair) {
        assert(cut === reference)
        for (r <- rowsRange; i <- lanes) {
          val tag = slot(r.U(rowBits.W), i)
          when(live(i)(r)) { assert(keep(i)(r) === (age(tag) <= age(reference))) }
        }
      }
      selected
    } else {
      cut := reference
      repair := !fullFlush && misses(cut)
      lanes.map(i => exValid(i) && tags(i) === cut)
    }
    val branch = Mux1H(winner, exResult)
    correctedPc := Mux(branch.taken, branch.target, branch.pc + 4.U)
    known := errors & bits(rowsRange.flatMap(r => lanes.map(i => keep(i)(r))))

    // At dispatch the speculative map describes exactly this packet.
    // A lane-zero redirect undoes the second writer, even on a WAW.
    val maps = Mem(rows, Vec(32, UInt(tagBits.W)))
    val suffix = Mem(rows, UInt((5 + tagBits).W))
    val names = Reg(Vec(rows, lanesOf(UInt(tagBits.W))))
    when(push) {
      maps(tail) := speculative
      val u = dispatch(1)
      val rd = Mux(dispatchMask(1) && u.decoded.op.writes, u.decoded.op.dec.rd, 0.U)
      suffix(tail) := Cat(rd, u.old)
      names(tail) := VecInit(dispatch.map(_.dest))
    }
    val row = cut(slotBits - 1, 1)
    val undo = suffix(row)
    val rd = undo(4 + tagBits, tagBits)
    val restored = WireDefault(maps(row))
    when(!cut(0) && rd =/= 0.U) { restored(rd) := undo(tagBits - 1, 0) }

    // Recompute ownership after concurrent retirement. A saved free list
    // would lose names released since dispatch. Preserve unfinished writers
    // and any same-cycle wakeups in the surviving prefix.
    val retained = rowsRange.flatMap { r =>
      lanes.map(i => bit(names(r)(i), survivors(i)(r) && names(r)(i) =/= 0.U))
    }.reduce(_ | _)
    // Observe registered ownership, keeping test instrumentation off
    // the combinational EX-to-recovery path.
    control.get.freeNames.get := freeCount
    when(repair) {
      assert(PopCount(winner) === 1.U && (usedNext & retained) === 0.U)
      assert((age(cut) >> 1) < count)
      speculative := restored
      free := ~(usedNext | retained)
      busy := busy & ~wake & retained
      tail := row + 1.U
      count := (row - head) +& 1.U - pop.asUInt
      lastStore := Mux1H(winner, ex.map(_.precedingStore))
    }
  }

  events.occupiedRows := count
  events.pending := PopCount(pending.asUInt)
  events.bypass := skipped.asUInt.orR
  events.contention := contended.asUInt.orR
  events.blockedRob := blockedRob
  events.blockedPrf := blockedPrf
  events.memoryConflict := conflict.asUInt.orR
  events.forwarded := forwarded
  events.redirect := redirect
  events.predictedTaken := PopCount(lanes.map(i => accept(i) && bank(i).result.taken && !miss(i)))
  events.pairGrant.foreach(_ := PopCount(selectedLink.get))
  events.pairRetire.foreach(_ := PopCount(lanes.map(i => accept(i) && bank(i).paired.get)))
  events.issueMask := issue.asUInt
  val writing = lanes.map(i => advance && !flush && dMask(i) && d(i).op.writes)
  events.allocated := (if (deep) PopCount(writing) else PopCount(allocated))
  assert(PopCount(allocated) === PopCount(writing))
  events.freed := (if (retimed) returned else PopCount(released))
  io.issued := PopCount(issue)
  io.block := MuxCase(Block.full, Seq(
    (halted || fault.asUInt.orR) -> Block.stop, redirect -> Block.redirect,
    (io.mem.valid && !io.mem.ready) -> Block.waitMem,
    events.memoryConflict -> Block.port, blockedRob -> Block.control,
    blockedPrf -> Block.waw, !pending.asUInt.orR -> Block.fill, !issue.asUInt.orR -> Block.raw))

  assert(count <= rows.U)
  assert(!free(0) && !busy(0) && prf(0) === 0.U)
  assert((used & free) === 0.U && PopCount(used) === 32.U)
  assert((wake & ~busy) === 0.U)
  assert(!halted || (count === 0.U && !io.mem.valid && !accept.asUInt.orR))
}

object GenerateSpecu extends App {
  _root_.circt.stage.ChiselStage.emitSystemVerilogFile(
    new RiscvSpeculative(), args = Array("--target-dir", "generated"),
    firtoolOpts = Array("--disable-all-randomization", "--strip-debug-info",
      "--lowering-options=disallowLocalVariables,disallowPackedArrays"))
}
