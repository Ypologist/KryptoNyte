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
                  drain: Boolean = false, fusion: Boolean = false, splitTarget: Boolean = false,
                  indexed: Boolean = false, stream: Boolean = false,
                  turnover: Boolean = false, btbEntries: Int = 0,
                  classifyInFetch: Boolean = false, returnDepth: Int = 0, steer: Boolean = false,
                  relay: Boolean = false, tagMatch: Boolean = false,
                  routes: Int = 0, probeLoads: Boolean = false, observeBlocks: Boolean = false,
                  checkpoint: Boolean = false, stagedCut: Boolean = false, solo: Boolean = false,
                  multiply: Option[(UInt, UInt, UInt) => UInt] = None,
                  laneStages: Int = 0,
                  compound: Option[(UInt, UInt, UInt, UInt) => (UInt, UInt)] = None,
                  zmmul: Boolean = false, privateLoads: Boolean = false,
                  storeLookup: Boolean = false, paceLoads: Boolean = false,
                  fastInteger: Boolean = false, storeDepth: Int = 0, loadPorts: Int = 1,
                  balanceStores: Boolean = false, finishStores: Boolean = false,
                  dispatchReady: Boolean = false, holdPulse: Boolean = false,
                  productReady: Boolean = false, responseWake: Boolean = false,
                  predictLoad: Boolean = false, localDirection: Boolean = false,
                  leadInteger: Boolean = false, splitPermission: Boolean = false,
                  resumeSuffix: Boolean = false, warmDirection: Boolean = false,
                  registerPreview: Boolean = false, splice: Boolean = false,
                  serviceTurn: Boolean = false, targetFetch: Boolean = false,
                  spareRead: Boolean = false, prepareTurn: Boolean = false) {
  require(!splice || (registerPreview && turnover && splitPermission && !solo && (!resumeSuffix || serviceTurn)))
  // The cumulative checkpoint pipeline includes every Spark64 execution
  // path. Other checkpoint configurations retain their original contract.
  val rejoin = checkpoint && registerPreview
  require(!prepareTurn || serviceTurn)
  require(!spareRead || (targetFetch && serviceTurn && loadPorts == 2))
  require(!targetFetch || (rejoin && splice && routes == 0 && !observeBlocks && !probeLoads))
  require(!serviceTurn || (rejoin && splice && resumeSuffix))
  require(!rejoin || (stagedCut && splitPermission && (!leadInteger || splice) && warmDirection))
  require(!warmDirection || localDirection)
  require(!registerPreview || predictLoad)
  require(!resumeSuffix || (turnover && drain && stream && !solo && splitPermission))
  require(!splitPermission || predictLoad)
  require(!leadInteger || predictLoad)
  require(!localDirection || holdPulse)
  require(!predictLoad || (holdPulse && loadPorts == 2))
  require(!responseWake || (holdPulse && loadPorts == 2))
  require(!productReady || holdPulse)
  require(!holdPulse || (fastInteger && finishStores && !dispatchReady))
  require(!dispatchReady || (fastInteger && finishStores))
  require(!finishStores || balanceStores)
  require(!balanceStores || storeDepth > 0)
  require(loadPorts == 1 || (loadPorts == 2 && storeDepth > 0))
  val splitStores = storeDepth > 0
  require(!splitStores || (paceLoads && tagMatch && isPow2(storeDepth) &&
    storeDepth >= width && storeDepth <= entries))
  require(!fastInteger || (tagMatch && paceLoads && laneStages == 4))
  require(!paceLoads || storeLookup)
  require(!storeLookup || privateLoads)
  require(!privateLoads || (width == 4 && (entries == 32 || entries == 64) && turnover && laneStages == 4 &&
    compound.isEmpty && !probeLoads && !fusion && !indexed && (!checkpoint || rejoin)))
  require(!zmmul || multiply.isEmpty, "Select only one product implementation")
  require(routes == 0 || (isPow2(routes) && routes >= 4 && routes <= 128))
  val blockStudy = routes > 0 || probeLoads || observeBlocks
  require(!blockStudy || (tagMatch && width == 4 && drain && entries == 32),
    "The packet study uses Tag, four-word fetch and three-bit observer row indices")
  require(!tagMatch || relay, "The registered tag match feeds the Relay operand network")
  require(!relay || steer, "Relay changes only the Ahead fixed-latency ALU path")
  require(!stagedCut || (checkpoint && extraRegisters >= 4 * width),
    "Registered prefix recovery needs a full window plus four spare rows of names")
  require(!checkpoint || steer, "Checkpointed conditional recovery starts from Ahead")
  require(!(checkpoint && relay) || rejoin, "Relay and checkpoint recovery are separate experiments")
  require(returnDepth == 0 || (turnover && returnDepth >= 2 && returnDepth <= 32))
  val stackOnly = returnDepth > 0 && btbEntries == 0
  require(!steer || stackOnly, "Isolate early fetch on the D7 return-stack control")
  require(!classifyInFetch || btbEntries > 0)
  require(btbEntries == 0 || (turnover && isPow2(btbEntries) && btbEntries >= 4 &&
    btbEntries <= 1024), "Use a power-of-two JALR table on the sustained D7 control")
  require(!turnover || stream, "Full-row reuse requires a successor snapshot")
  require(!stream || (drain && !indexed && !fusion), "Isolate D7 retirement experiments")
  require(!indexed || (drain && !fusion), "Isolate the D7 data-pair experiment")
  require(!splitTarget || fusion)
  require(!fusion || drain, "Call fusion uses D7's terminal prefix and delayed load port")
  require(!solo || (drain && !stream), "Solo qualifies its own row exchange with exclusive ownership")
  require(multiply.isEmpty || drain, "The product follows D7's two execute stages")
  require(multiply.isEmpty || !(fusion || indexed || solo), "Keep product, fusion and SMT controls separate")
  require(multiply.isEmpty || !steer || (paceLoads && (!checkpoint || rejoin) && (!relay || tagMatch)),
    "Only the paced local lanes implement cumulative fetch and tag bypass")
  require(!(multiply.isDefined && turnover) || extraRegisters >= 4 * width,
    "A sustained product exchange needs four spare rows of names")
  require(compound.isEmpty || (laneStages == 4 && turnover && width == 4))
  require(laneStages == 0 || (laneStages >= 3 && multiply.nonEmpty && drain))
  val localProducts = laneStages > 0
  val sharedProduct = if (localProducts) None else multiply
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

/** Store tickets use one more bit than the ROB slot number. At most
  * depth consecutive tickets are live. Dispatch never overwrites a
  * live ticket, even on the edge which retires the oldest store.
  */
private[riscv] class PendingStores(p: Window, retired: UInt) {
  private val n = p.storeDepth
  private val indexBits = log2Ceil(n)
  private def index(t: UInt): UInt = t(indexBits - 1, 0)
  private val slots = 0 until n
  private val valid = RegInit(VecInit(slots.map(_ => false.B)))
  private val addressValid = RegInit(VecInit(slots.map(_ => false.B)))
  private val dataValid = RegInit(VecInit(slots.map(_ => false.B)))
  private val address = Reg(Vec(n, UInt(32.W)))
  private val payload = Reg(Vec(n, UInt(32.W)))
  private val size = Reg(Vec(n, UInt(2.W)))
  // Decode the store's byte enables once at address capture. Every
  // lookup still checks the current ticket, valid bits and known mask.
  private val byteMask = if (p.splitPermission) Some(Reg(Vec(n, UInt(4.W)))) else None
  private val head = index(retired)
  def occupancy: UInt = PopCount(valid)
  def reserve(ticket: UInt, width: UInt, fire: Bool): Unit = {
    val slot = index(ticket)
    when(fire) {
      assert(!valid(slot))
      valid(slot) := true.B
      addressValid(slot) := false.B
      dataValid(slot) := false.B
      size(slot) := width
    }
  }

  // Address and data need not be issued on the same edge. Re-reading an
  // already collected operand at final execution cannot change its value.
  def collect(ticket: UInt, addr: UInt, word: UInt, fields: UInt): Unit = {
    val slot = index(ticket)
    when(fields.orR) {
      assert(valid(slot) && ticket - retired < n.U)
      when(fields(0)) {
        when(addressValid(slot)) { assert(address(slot) === addr) }
        byteMask.foreach { masks =>
          val sz = size(slot)
          val aligned = !Mux(sz(1), addr(1,0).orR, sz(0) && addr(0))
          masks(slot) := Mux(aligned, lanesFor(addr, sz), 0.U)
        }
        address(slot) := addr
        addressValid(slot) := true.B
      }
      when(fields(1)) {
        when(dataValid(slot)) { assert(payload(slot) === word) }
        payload(slot) := word
        dataValid(slot) := true.B
      }
    }
  }
  def ordered(op: Result): Result = {
    val out = WireDefault(op)
    when(op.store) {
      assert(valid(head) && addressValid(head) && dataValid(head))
      assert(address(head) === op.data && payload(head) === op.storeData)
      out.data := address(head)
      out.storeData := payload(head)
    }
    out
  }
  def release(commit: Bool, cleanup: Bool): Unit = {
    when(commit) { assert(valid(head)); valid(head) := false.B }
    when(cleanup) { valid.foreach(_ := false.B) }
  }

  // Keep only the half-open ticket interval [retired, cut). Tags
  // include the wrap bit. A concurrent older commit can only further
  // shorten that interval. Address/data validity is reset on reserve.
  def rewind(cut: UInt, fire: Bool): Unit = {
    val remaining = cut - retired
    when(fire) {
      assert(remaining <= occupancy)
      for (i <- slots) {
        when((i.U(indexBits.W) - head) >= remaining) { valid(i) := false.B }
      }
    }
  }

  // The load's ticket excludes itself and every younger store. Reject
  // unknown or crossing addresses. A younger partial overlap vetoes even
  // a fully covering older word. Never merge an unproven byte from RAM.
  def lanesFor(a: UInt, sz: UInt): UInt =
    Mux(sz(1), 15.U(4.W), Mux(sz(0), Mux(a(1), 12.U(4.W), 3.U(4.W)), UIntToOH(a(1,0), 4)))

  // With finishStores the third field belongs to WB. Permission and
  // the decision to wake a destination always remain in EX2.
  def lookup(ticket: UInt, addr: UInt, width: UInt, enabled: Bool,
             launchTicket: Option[UInt] = None, format: UInt => UInt = x => x,
             launchMask: Option[UInt] = None): (Bool, Bool, UInt) = {
    val count = ticket - retired
    val expected = slots.map(i => (i.U(indexBits.W) - head) < count)
    def prefix(slot: UInt): UInt = UIntToOH(slot, n) - 1.U
    val (older, low) = if (p.balanceStores) {
      // EX1 knows the exact ticket interval even before its address is
      // available. A concurrent release can remove the head but cannot
      // recycle its valid slot on this edge. New reservations are younger.
      val t = launchTicket.get
      val top = prefix(index(t))
      val bottom = prefix(head)
      val crosses = t(indexBits) =/= retired(indexBits)
      val interval = Mux(crosses, top | ~bottom, top & ~bottom)
      val prior = Reg(UInt(n.W))
      val split = Reg(UInt(n.W))
      prior := interval
      split := top
      val mask = prior & valid.asUInt
      when(enabled) { assert(mask === VecInit(expected).asUInt) }
      (mask.asBools, split)
    } else (expected, prefix(index(ticket)))
    when(enabled) { assert(count <= n.U) }
    def aligned(a: UInt, sz: UInt) = !Mux(sz(1), a(1,0).orR, sz(0) && a(0))
    def lanes(a: UInt, sz: UInt) =
      (Mux(sz(1), 15.U(4.W), Mux(sz(0), 3.U(4.W), 1.U(4.W))) << a(1,0))(3,0)
    val need = if (p.finishStores) RegNext(launchMask.get) else lanes(addr, width)
    val masks = slots.map(i => if (p.splitPermission) byteMask.get(i)
      else if (p.finishStores) lanesFor(address(i), size(i))
      else lanes(address(i), size(i)))
    if (p.finishStores) {
      when(enabled && aligned(addr, width)) { assert(need === lanes(addr, width)) }
    }
    val known = slots.map { i =>
      val ok = aligned(address(i), size(i))
      if (p.splitPermission) {
        when(valid(i) && addressValid(i)) {
          assert(masks(i) === Mux(ok, lanesFor(address(i), size(i)), 0.U))
        }
      }
      !older(i) || (valid(i) && addressValid(i) && (if (p.splitPermission) masks(i).orR else ok))
    }.reduce(_ && _)
    val any = if (p.balanceStores) older.reduce(_ || _) else count.orR
    val safe = any && aligned(addr, width) && known
    val overlap = VecInit(slots.map(i => older(i) && address(i)(31,2) === addr(31,2) &&
      (masks(i) & need).orR)).asUInt
    // Search backwards from the position immediately before the load.
    val below = overlap & low
    def newest(bits: UInt) = Reverse(PriorityEncoderOH(Reverse(bits)))
    val last = if (p.balanceStores) Mux(below.orR, newest(below), newest(overlap))
      else newest(Mux(below.orR, below, overlap))
    val covered = Mux1H(last, slots.map(i => dataValid(i) && (masks(i) & need) === need))
    // In the balanced version, shift and sign-extend each candidate
    // in parallel with address comparison and circular priority.
    val raw = if (p.balanceStores) {
      val choices = slots.map { i =>
        val offset = addr(1,0) - address(i)(1,0)
        format(payload(i) >> (offset << 3))
      }
      // Capture both the data and the winner on the same edge. The
      // physical slot can be reused before this load reaches retirement.
      if (p.finishStores) {
        val pick = Reg(UInt(n.W))
        pick := last
        Mux1H(pick, choices.map(x => RegNext(x)))
      } else Mux1H(last, choices)
    } else {
      val offset = addr(1,0) - Mux1H(last, address.map(_(1,0)))
      format(Mux1H(last, payload) >> (offset << 3))
    }
    when(enabled && safe && overlap.orR) {
      assert(PopCount(last) === 1.U)
      for (i <- slots) {
        when(overlap(i)) { assert((i.U(indexBits.W) - head) <= (OHToUInt(last) - head)) }
      }
    }
    (safe && !overlap.orR, safe && overlap.orR && covered, raw)
  }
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
  val fragment = if (p.splitStores) Some(UInt(2.W)) else None
  val priorStores = if (p.probeLoads || p.privateLoads) Some(UInt((p.slotBits + 1).W)) else None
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
  // This load-queue entry owns a value already in the physical file.
  val resolved = if (p.privateLoads) Some(Bool()) else None
  val forwarded = Bool()
  val value = UInt(32.W)
  val fromStack = if (p.returnDepth > 0) Some(Bool()) else None
  val indirectHit = if (p.btbEntries > 0) Some(Bool()) else None
  val foldedLink = if (p.fusion) Some(Bool()) else None
}

/** One fetch packet and one hart. The first word always has two zero
  * low bits in its result, so JALR immediate bit one detects a bad target
  * before addition. Keep such faults on the ordinary two-operation path.
  */
object CallPair {
  def encoding(upper: UInt, jump: UInt): Bool = {
    val rd = upper(11, 7)
    val kind = upper(6, 0)
    (kind === RiscvOpcodes.LUI || kind === RiscvOpcodes.AUIPC) &&
      (rd === 1.U || rd === 5.U) && rd === jump(19, 15) && rd === jump(11, 7) &&
      jump(6, 0) === RiscvOpcodes.JALR && jump(14, 12) === 0.U && !jump(21)
  }
}

/** The original ADD remains a real writer. Only a zero-displacement load
  * can reuse its exact sum, with both destinations and fault PCs preserved.
  */
object IndexedPair {
  def encoding(a: UInt, b: UInt): Bool = {
    val rd = a(11, 7)
    val width = b(14, 12)
    (a & "hfe00707f".U) === "h33".U && rd =/= 0.U &&
      a(19, 15) =/= 0.U && a(24, 20) =/= 0.U &&
      b(6, 0) === RiscvOpcodes.LOAD && b(31, 20) === 0.U &&
      (width <= 2.U || width === 4.U || width === 5.U) &&
      b(19, 15) === rd && b(11, 7) =/= 0.U
  }
}

class IndexedSlot(p: Window) extends Bundle {
  val valid = Bool()
  val pc = UInt(32.W)
  val inst = UInt(32.W)
  val dest = UInt(p.tagBits.W)
  val old = UInt(p.tagBits.W)
}

class LinkPlan extends Bundle {
  val valid = Bool()
  val target = UInt(32.W)
  val link = UInt(32.W)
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
  // Attribute hits at acceptance. A stale target counts in both totals.
  val repair = if (p.checkpoint) Some(Bool()) else None
  val repairedMiss = if (p.checkpoint) Some(Bool()) else None
  val surviving = if (p.checkpoint) Some(UInt((p.slotBits + 1).W)) else None
  val earlyParked = if (p.steer) Some(Bool()) else None
  val earlyUsed = if (p.steer) Some(Bool()) else None
  val rasHit = if (p.returnDepth > 0) Some(Bool()) else None
  val rasWrong = if (p.returnDepth > 0) Some(Bool()) else None
  val btbHit = if (p.btbEntries > 0) Some(Bool()) else None
  val btbWrong = if (p.btbEntries > 0) Some(Bool()) else None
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

/** A small shift stack. The top is always in element zero. A full push
  * loses only the oldest entry. A pop followed by a push replaces the top
  * (or inserts one entry on underflow). Addresses omit two alignment bits.
  */
class ReturnState(depth: Int) extends Bundle {
  val valid = UInt(depth.W)
  val words = Vec(depth, UInt(30.W))
  def update(pop: Bool, push: Bool, link: UInt): Unit = {
    when(push) {
      words(0) := link
      // Pop plus push on a live stack replaces just the top.
      when(!pop || !valid(0)) {
        valid := Cat(valid(depth-2, 0), true.B)
        for (j <- 1 until depth) { words(j) := words(j-1) }
      }
    }.elsewhen(pop) {
      valid := valid >> 1
      for (j <- 0 until depth-1) { words(j) := words(j+1) }
    }
  }
}

object ReturnHint {
  def link(rd: UInt): Bool = rd === 1.U || rd === 5.U
  def canonical(w: UInt): Bool = w(6, 0) === RiscvOpcodes.JALR &&
    w(14, 7) === 0.U && w(31, 20) === 0.U && link(w(19, 15))
  def action(w: UInt): (Bool, Bool) = {
    val dest = w(11, 7)
    val base = w(19, 15)
    val jalr = w(6, 0) === RiscvOpcodes.JALR && w(14, 12) === 0.U
    val pop = jalr && link(base) && base =/= dest
    val push = (jalr || w(6, 0) === RiscvOpcodes.JAL) && link(dest)
    (pop, push)
  }
}

/** A D7 context exports register reads, not a private copy of the ALUs.
  * Only one context per lane can be reading. Its local tag and valid
  * pipeline steer the result back, including across another hart's flush.
  */
class SharedWindowPort(solo: Boolean) extends Bundle {
  val exclusive = if (solo) Some(Input(Bool())) else None
  val fetchRequest = Output(Bool())
  val fetchGrant = Input(Bool())
  val commitRequest = Output(Bool())
  val commitGrant = Input(Bool())
  val ready = Output(Vec(4, Bool()))
  val grant = Input(Vec(4, Bool()))
  val reading = Output(Vec(4, Bool()))
  val operands = Output(Vec(4, new Operands))
  val result = Input(Vec(4, new Result))
}

/** Optional Flow32 floating-point interface. Tags are ROB slots. Only the
  * oldest terminal may request architectural side effects or report a fault.
  */
class FloatingPort extends Bundle {
  val mask = Output(UInt(4.W))
  val row = Output(UInt(3.W))
  val head = Output(UInt(3.W))
  val words = Output(Vec(4, UInt(32.W)))
  val cleanup = Output(Bool())
  val valid = Output(Bool())
  val tag = Output(UInt(5.W))
  val inst = Output(UInt(32.W))
  val operand = Output(UInt(32.W))
  val ready = Input(Bool())
  val cause = Input(UInt(4.W))
  val tval = Input(UInt(32.W))
  val result = Input(UInt(32.W))
}

class RiscvSpeculative(val p: Window = Window(), shared: Boolean = false,
                       floating: Boolean = false) extends Module {
  require(!floating || (!p.privateLoads && p.width == 4 && p.entries == 32 && p.turnover && p.localProducts &&
    !p.blockStudy && !p.relay && !p.checkpoint && p.compound.isEmpty && !shared))
  val fp = if (floating) Some(IO(new FloatingPort)) else None
  def fpWord(i: UInt): Bool = if (!floating) false.B else {
    val op = i(6,0)
    Seq(7,39,67,71,75,79,83).map(n => op === n.U).reduce(_ || _) ||
      (op === 115.U && i(14,12).orR)
  }
  require(!shared || (p.drain && !p.stream && !p.indexed && !p.fusion && p.multiply.isEmpty),
    "SimulNyte shares the D7 integer lanes with per-context retirement grants")
  require(!p.solo || shared)
  override def desiredName = if (shared) "D7Context" else "RiscvSpeculative"
  val link = if (shared) Some(IO(new SharedWindowPort(p.solo))) else None
  import p._
  val io = IO(new CoreIO(width))
  // An optional, nonbinding peek at side-effect-free private scratch RAM.
  // Leave permission low on buses or memories with external writers.
  val permitPreview = if (probeLoads) Some(IO(Input(Bool()))) else None
  val preview = if (probeLoads) Some(IO(Output(Bool()))) else None
  // The direct RAM may decline any early beat. No second data port.
  val permitPrivate = if (privateLoads) Some(IO(Input(Bool()))) else None
  val privateRead = if (privateLoads) Some(IO(Output(Bool()))) else None
  // The second SRAM port is read-only, never a binding bus transaction.
  // A refused one-edge offer cannot change the store queue or raise a trap.
  val load2 = if (loadPorts == 2) Some(IO(new Bundle {
    val valid = Output(Bool())
    val addr = Output(UInt(32.W))
    val ready = Input(Bool())
    val data = Input(UInt(32.W))
    val error = Input(Bool())
  })) else None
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
  // Optional asynchronous instruction port. Decode can retarget the
  // current read, including a return. Feed the *same* selected base to
  // the address pins, counter rotation, PC tags and immediate carry sums.
  val fetchBase = if (targetFetch) Wire(UInt(32.W)) else pc
  io.fetchPc := fetchBase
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
  // Store a small load descriptor alongside slots 1..3. Its valid bit
  // is replaced on every push, including nonmatches after wraparound.
  // An ADD's completion survives partial retirement until the row pops.
  val indexedSlots = if (indexed) Some(lanes.tail.map(_ => Mem(rows, new IndexedSlot(p)))) else None
  val indexedHead = indexedSlots.map(_.map(_(head)))
  // Select the successor only when the current packet really empties
  // this row. Data, terminal classification and valid bits travel together.
  // For sustained throughput, register a promise with the snapshot.
  // Only a nonempty, completed row with no terminal can promise a
  // pop. No late memory response or cleanup feeds the read address.
  val promised = if (turnover || solo) RegInit(false.B) else false.B
  // When the terminal owns the last live slot, a *successful* ordered
  // handshake may select the successor for the next snapshot. This is
  // not a registered promise: neither dispatch credit nor another store
  // is granted on that assumption. A denied or faulting beat stays put.
  val servicePop = if (serviceTurn) Some(Wire(Bool())) else None
  val lookAhead = if (serviceTurn) promised || servicePop.get
    else if (turnover || solo) promised else pop
  // The next read address follows a registered promise. A second
  // promise is legal only if the entire following row can also leave.
  val popTwo = if (splice) RegInit(false.B) else false.B
  val afterPop = if (splice) Mux(popTwo, head + 2.U, head + 1.U) else head + 1.U
  val sampleRow = if (stream || solo) Mux(lookAhead, afterPop, head) else head
  val plainRow = if (turnover || solo) Some(Wire(Bool())) else None
  val plan = if (drain) {
    val ordinary = lanes.map(i => completion(i)(sampleRow))
    if (!indexed) Some(ordinary)
    else Some(lanes.map { i =>
      if (i == 0) ordinary(i)
      else {
        val meta = indexedHead.get(i-1)
        val address = ordinary(i-1).result.data
        val unaligned = Mux(meta.inst(13), address(1, 0).orR, meta.inst(12) && address(0))
        val entry = WireDefault(0.U.asTypeOf(new Completion(p)))
        val r = entry.result
        r.pc := meta.pc
        r.inst := meta.inst
        r.rd := meta.inst(11, 7)
        r.load := true.B
        r.data := address
        r.cause := Mux(unaligned && !io.byteWindow, Cause.loadMisaligned, Cause.none)
        r.tval := address
        entry.dest := meta.dest
        entry.old := meta.old
        // No speculative access or forwarding for this load. An older
        // store must have finished successfully before the port is used.
        Mux(meta.valid, entry, ordinary(i))
      }
    })
  } else None
  val trainable = plan.map(_.map { entry =>
    val r = entry.result
    RegNext(r.inst(6, 0) === RiscvOpcodes.BRANCH && r.cause === Cause.none, false.B)
  })
  // A successful ordered handshake consumes the old terminal at this
  // edge. Prepare its suffix for *next* cycle, still stopping at any
  // incomplete lane or another terminal. Never skip a held transaction.
  val consumedTerminal = if (resumeSuffix) Some(Wire(lanesOf(Bool()))) else None
  val (bank, done) = if (drain) {
    val snapshot = plan.get.map(entry => RegNext(entry))
    val stops = lanes.map { i =>
      val stop = live(i)(sampleRow) && (!complete(i)(sampleRow) || terminal.get(i)(sampleRow))
      if (resumeSuffix) stop && !consumedTerminal.get(i) else stop
    }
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
  // During the transition to a single active hart an ordinary grant
  // can still pop the row being sampled. Never promise that stale copy.
  // The active mask may shrink until reset, never grow.
  val nextPromise = if (solo) link.get.exclusive.get && plainRow.get &&
    !cleanup && (promised || !pop)
    else if (turnover) plainRow.get && !cleanup else false.B
  if (turnover || solo) {
    promised := nextPromise
    when(promised) {
      if (solo) { assert(link.get.exclusive.get && link.get.commitGrant) }
      assert(pop && !cleanup)
    }
  }
  // Take an adjacent prefix through the same snapshot boundary. Only
  // a plain head row can lend spare slots. Disallow a second control
  // group, demand transaction or trap, so predictor training, external
  // side effects and fault priority remain those of the oldest row.
  val spliceRow = sampleRow + 1.U
  val joined = if (splice) Some(RegInit(0.U(width.W))) else None
  val neighbor = joined.map { mask =>
    val extras = lanes.init.map(i => completion(i)(spliceRow))
    val need = PopCount(lanes.map(i => live(i)(sampleRow)))
    val present = bits(lanes.map(i => live(i)(spliceRow)))
    val ordinary = lanes.init.map { i =>
      val opcode = extras(i).result.inst(6,0)
      present(i) && complete(i)(spliceRow) && !terminal.get(i)(spliceRow) &&
        opcode =/= RiscvOpcodes.BRANCH && opcode =/= RiscvOpcodes.JAL &&
        opcode =/= RiscvOpcodes.JALR
    }
    val prefix = bits(lanes.map { i =>
      if (i == width-1) false.B else nextPromise && need < (width-i).U &&
        ordinary.take(i+1).reduce(_ && _)
    })
    mask := prefix
    popTwo := prefix.orR && prefix === present
    val watchJoined = WireDefault(mask)
    dontTouch(watchJoined)
    when(mask.orR) {
      assert(promised && pop && count >= 2.U && !cleanup)
      assert(popTwo === (mask === bits(lanes.map(i => live(i)(head + 1.U)))))
    }
    extras.map(b => RegNext(b))
  }
  val accept = Wire(lanesOf(Bool()))
  val fault = Wire(lanesOf(Bool()))
  // A resampled row excludes its accepted prefix. In stream mode a
  // pop samples a different row, whose lane numbers start afresh.
  // Blocked transfers retain the same address, data and tag. A miss
  // invalidates even a prefetched successor, then the cleanup sample.
  // A row snapshot sampled on a repair edge must already exclude
  // discarded lanes, including the same-row suffix of the branch.
  val sampleKeep = if (checkpoint) Some(Wire(lanesOf(Bool()))) else None
  val repaired = if (checkpoint) Some(RegInit(VecInit(lanes.map(_ => 0.U(rows.W))))) else None
  val active = if (drain) {
    val discard = if (turnover || solo) RegNext((pop && !lookAhead) || cleanup, true.B)
                  else if (stream || solo) cleanup || RegNext(cleanup, true.B)
                  else RegNext(pop || cleanup, true.B)
    val sampledRow = if (stream || solo) Some(RegNext(sampleRow)) else None
    lanes.map { i =>
      val validEntry = if (checkpoint) live(i)(sampleRow) && sampleKeep.get(i) else false.B
      val sampled = RegNext(if (checkpoint) validEntry else live(i)(sampleRow), false.B)
      val same = if (stream || solo) !lookAhead else true.B
      val consumed = if (stream || solo) RegNext((accept(i) || fault(i)) && same, false.B)
                     else RegNext(accept(i) || fault(i), false.B)
      val spent = joined.map(mask => RegNext(mask(i) && !popTwo, false.B)).getOrElse(false.B)
      val valid = sampled && !consumed && !discard && !spent
      if (stream || solo) {
        when(valid) { assert(sampledRow.get === head && live(i)(head)) }
      }
      valid
    }
  } else lanes.map(i => live(i)(head))
  // Consume the prepared prefix only when this context owns retirement.
  // The pipeline keeps filling and waking independently of that decision.
  link.foreach(_.commitRequest := !cleanup && !halted &&
    lanes.map(i => active(i) && done(i)).reduce(_ || _))
  def admitted(eligible: Bool): Bool =
    link.map(port => eligible && port.commitGrant).getOrElse(eligible)
  val sampledDone = if (drain) Some(lanes.map(i => RegNext(complete(i)(sampleRow), false.B))) else None
  val request = Wire(lanesOf(Bool()))
  val fpRequest = fp.map(_ => Wire(lanesOf(Bool())))
  fp.foreach { port =>
    val selected = fpRequest.get
    port.valid := selected.asUInt.orR
    port.head := head
    port.cleanup := cleanup
    port.inst := Mux1H(selected, bank.map(_.result.inst))
    port.operand := Mux1H(selected, bank.map(_.result.data))
    port.tag := Cat(head, OHToUInt(selected))
    assert(PopCount(selected) <= 1.U && !(port.valid && request.asUInt.orR))
  }
  val mem = Mux1H(request, bank.map(_.result))
  val forwarded = (request.asUInt & bits(bank.map(_.forwarded))).orR
  // The real ordered transaction always wins, even on a blocked port.
  // Keep valid, write enables, handshake and fault ownership at retirement.
  val peekData = if (probeLoads) Some(Wire(new Result)) else None
  val retiredStore = if (splitStores) Some(RegInit(0.U((slotBits + 1).W))) else None
  val storeQueue = retiredStore.map(headTicket => new PendingStores(p, headTicket))
  val portOp = if (probeLoads) Mux(preview.get, peekData.get, mem)
    else storeQueue.map(_.ordered(mem)).getOrElse(mem)
  val readData = Access(io.mem, request.asUInt.orR && !forwarded, portOp, io.byteWindow)
  val miss = Wire(lanesOf(Bool()))
  val conflict = Wire(lanesOf(Bool()))
  val records = Wire(lanesOf(new Commit))
  val newNames = Wire(lanesOf(UInt(phys.W)))
  val oldNames = Wire(lanesOf(UInt(phys.W)))
  val retiringLoads = Wire(lanesOf(UInt(phys.W)))
  val linkWrites = if (fusion) Some(Wire(lanesOf(Bool()))) else None
  val nextMap = WireDefault(committed)
  var prefix: Bool = true.B
  var seenMemory: Bool = false.B
  for (i <- lanes) {
    val b = bank(i)
    val r = b.result
    val candidate = if (drain) admitted(active(i) && done(i)) else prefix && active(i) && done(i)
    val except = r.cause =/= Cause.none
    val portFree = if (drain) true.B else !seenMemory
    // Count a second completed memory operation behind this port user,
    // even when the prefix deliberately ends at the first transfer.
    conflict(i) := (if (drain) active(i) && sampledDone.get(i) && r.memory &&
      request.take(i).foldLeft(false.B)(_ || _) else candidate && r.memory && !portFree)
    val special = fpWord(r.inst)
    fpRequest.foreach(_(i) := candidate && !except && special)
    val resolved = b.resolved.getOrElse(false.B)
    request(i) := candidate && r.memory && portFree && !except && !special && !resolved
    val accessError = request(i) && !b.forwarded && io.mem.ready && io.mem.error
    fault(i) := (candidate && except) || accessError
    accept(i) := candidate && !except &&
      (!r.memory || resolved || (portFree && (b.forwarded || (io.mem.ready && !io.mem.error))))
    fp.foreach { port =>
      when(fpRequest.get(i)) {
        accept(i) := port.ready && port.cause === Cause.none
        fault(i) := port.ready && port.cause =/= Cause.none
      }
    }
    miss(i) := accept(i) && b.miss
    when(fault(i)) {
      if (!drain) halted := true.B
      trap.pc := r.pc
      trap.cause := Mux(except, r.cause, Mux(r.load, Cause.loadAccess, Cause.storeAccess))
      trap.tval := Mux(except, r.tval, r.data)
      fp.foreach { port =>
        when(fpRequest.get(i)) { trap.cause := port.cause; trap.tval := port.tval }
      }
    }
    val rec = records(i)
    rec.valid := accept(i)
    rec.pc := r.pc
    rec.inst := r.inst
    rec.rd := r.rd
    rec.data := Mux(r.load && !b.forwarded && !resolved, readData, b.value)
    fp.foreach { port => when(special) { rec.data := port.result } }
    rec.taken := r.taken
    val write = accept(i) && r.rd =/= 0.U
    newNames(i) := bit(b.dest, write)
    oldNames(i) := bit(b.old, write)
    when(write) { nextMap(r.rd) := b.dest }
    val portLoad = write && r.load && !resolved && (if (drain) true.B else !b.forwarded)
    if (fusion) {
      val link = accept(i) && b.foldedLink.get
      linkWrites.get(i) := link
      // A load and a folded link each end a retirement prefix. They
      // cannot share an edge, so reuse D7's registered load write port.
      retiringLoads(i) := bit(b.dest, portLoad || link)
      if (i == 0) assert(!link)
      else {
        val prev = records(i-1)
        val pair = accept(i-1) && accept(i) && CallPair.encoding(prev.inst, r.inst)
        assert(link === pair)
        when(link) {
          assert(r.pc === prev.pc + 4.U && prev.rd === r.rd && r.rd =/= 0.U)
          assert(b.old === bank(i-1).dest && b.value === r.pc + 4.U && miss(i))
          val sum = prev.data + Cat(Fill(20, r.inst(31)), r.inst(31, 20))
          assert(r.target === Cat(sum(31, 1), false.B) && !sum(1))
        }
      }
    } else retiringLoads(i) := bit(b.dest, portLoad)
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
  if (indexed) {
    // Count the actual folded member only on a successful load commit.
    // Verilator reads this internal observation without adding an I/O pin.
    val consumed = lanes.tail.map { i =>
      val member = RegNext(indexedHead.get(i-1).valid, false.B)
      val add = bank(i-1).result
      val load = bank(i).result
      when(member && (request(i) || fault(i))) {
        assert(IndexedPair.encoding(add.inst, load.inst) && load.pc === add.pc + 4.U)
        assert(load.load && !bank(i).forwarded && load.data === add.data)
        assert(!active(i-1) || accept(i-1))
        assert(!pending(i)(head))
      }
      member && accept(i)
    }
    val indexedRetired = WireDefault(consumed.reduce(_ || _))
    dontTouch(indexedRetired)
    assert(PopCount(consumed) <= 1.U)
  }
  // Order the younger writes *after* the normal head writes. The
  // second read uses no additional retirement slots. Record each old
  // name, including the intermediate version of a cross-row WAW.
  val adjacent = neighbor.map { entries =>
    val commits = Wire(lanesOf(new Commit))
    commits := 0.U.asTypeOf(commits)
    for ((entry,i) <- entries.zipWithIndex) {
      val r = entry.result
      val rec = commits(i)
      rec.valid := joined.get(i)
      rec.pc := r.pc
      rec.inst := r.inst
      rec.rd := r.rd
      rec.data := entry.value
      rec.taken := r.taken
      when(rec.valid) {
        assert(live(i)(head + 1.U) && complete(i)(head + 1.U))
        assert(!r.store && (!r.load || entry.resolved.get) && !entry.miss && r.cause === Cause.none)
        when(r.rd.orR) { nextMap(r.rd) := entry.dest }
      }
    }
    commits
  }
  def extraNames(old: Boolean): UInt = neighbor.get.zipWithIndex.map { case (b, i) =>
    bit(if (old) b.old else b.dest, joined.get(i) && b.result.rd.orR)
  }.reduce(_ | _)
  val headAccepted = PopCount(accept)
  val guestOffset = if (splice) Some(lanes.map(i => i.U(log2Ceil(width).W) - headAccepted(log2Ceil(width)-1,0))) else None
  // Pack a partially retired row for the common Chapter 19 trace interface.
  val first = PriorityEncoder(bits(active))
  for (i <- lanes) {
    io.retire(i) := records(first + i.U)
    io.retire(i).valid := (first +& i.U) < width.U && records(first + i.U).valid
    adjacent.foreach { extra =>
      when(i.U >= headAccepted) { io.retire(i) := extra(guestOffset.get(i)) }
    }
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
  servicePop.foreach { advanceOnAck =>
    if (prepareTurn) {
      // Decode the type and permission of a terminal with the snapshot.
      // Only its actual port response is late. Stay on this row if any
      // younger entry remains, including one that has not completed.
      val finalBeats = lanes.map { i =>
        val e = plan.get(i)
        val r = e.result
        val demand = RegNext(r.memory && !e.resolved.get && r.cause === Cause.none, false.B)
        val last = !active.drop(i+1).foldLeft(false.B)(_ || _)
        val offer = active(i) && done(i) && demand && last
        offer && (bank(i).forwarded || (io.mem.ready && !io.mem.error))
      }
      advanceOnAck := finalBeats.reduce(_ || _)
      assert(advanceOnAck === (pop && request.asUInt.orR))
    } else advanceOnAck := pop && request.asUInt.orR
    when(advanceOnAck) {
      assert(!promised && !cleanup && !fault.asUInt.orR)
      assert((request.asUInt & accept.asUInt).orR && !joined.get.orR)
    }
  }
  consumedTerminal.foreach { skip =>
    for (i <- lanes) {
      skip(i) := !lookAhead && !pop && request(i) && accept(i)
      when(skip(i)) {
        assert(!cleanup && !fault(i) && !miss(i))
        assert(live(i)(head) && complete(i)(head) && terminal.get(i)(head))
      }
    }
  }
  if (drain) {
    if (checkpoint) {
      // A repaired miss still counts and trains on its actual retirement.
      // It must not wipe out the corrected path for a second time.
      val already = lanes.map(i => miss(i) && repaired.get(i)(head)).reduce(_ || _)
      events.repairedMiss.get := already
      recovering.get := miss.asUInt.orR && !already
      assert(PopCount(miss) <= 1.U)
    } else recovering.get := miss.asUInt.orR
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
  // On a coincident older terminal, both paths discard the younger
  // suffix. Prepare that discard locally, but veto redirection. The
  // following full cleanup has priority over every checkpoint restore.
  val veto = if (stagedCut) Some(Wire(Bool())) else None
  val visibleRepair = if (stagedCut) repair && !veto.get else repair
  val redirect = commitRedirect || visibleRepair
  val flush = fullFlush || repair
  val stopGrant = if (rejoin) flush else cleanup
  val restart = Mux1H(miss, bank.map(b =>
    Mux(b.result.taken, b.result.target, b.result.pc + 4.U)))
  val recoveryPc = if (checkpoint) Mux(repair, correctedPc, RegNext(restart))
    else if (early) correctedPc else if (drain) RegNext(restart) else restart
  val restore = if (checkpoint) RegNext(repair, false.B) && !cleanup else false.B
  val restoreNames = if (checkpoint) Some(Wire(UInt(phys.W))) else None
  val restoreCount = if (checkpoint) Some(Wire(UInt((slotBits + 1).W))) else None

  // An execution redirect truncates a circular prefix, including the
  // redirecting instruction. A fault at the head always wins.
  val startSlot = slot(head, 0)
  def age(tag: UInt): UInt = tag - startSlot
  val prefixKeep = if (balanced || stagedCut) Some(Wire(UInt(entries.W))) else None
  def retain(tag: UInt): Bool =
    if (balanced || stagedCut) !fullFlush && (!repair || prefixKeep.get(tag))
    else if (early || checkpoint) !fullFlush && (!repair || age(tag) <= age(cut)) else !fullFlush
  val keep = lanes.map(i => bits(rowsRange.map(r => retain(slot(r.U(rowBits.W), i)))))
  val released = if (splice) oldNames.reduce(_ | _) | extraNames(true) else oldNames.reduce(_ | _)
  val installed = if (splice) newNames.reduce(_ | _) | extraNames(false) else newNames.reduce(_ | _)
  val usedNext = (used | installed) & ~released
  committed := nextMap
  used := usedNext

  // Fetch and prediction. Direct jumps always predict taken. A 64-entry
  // bimodal table learns conditional branches at commit. JALR predicts +4
  // unless the optional indirect target table supplies a validated tag.
  // Keep a private set of four counters at each PC index. The two
  // most recent retired directions select a counter before the IF mux.
  // No history is changed by a parked packet or a squashed branch.
  val directionSize = if (localDirection) 256 else 64
  val directionHi = log2Ceil(directionSize) + 1
  val histories = if (localDirection) Some(RegInit(VecInit(Seq.fill(directionSize)(0.U(2.W))))) else None
  val patterns = histories.map(_ => RegInit(VecInit(Seq.fill(directionSize)(
    // Before this history context has trained, use the last direction
    // as the weak prediction. The all-zero reset history still predicts N.
    VecInit(Seq.tabulate(4)(h => (if (warmDirection && h % 2 == 1) 2 else 1).U(2.W)))))))
  val counters = if (localDirection)
    VecInit(Seq.tabulate(directionSize)(j => patterns.get(j)(histories.get(j))))
  else RegInit(VecInit(Seq.fill(64)(1.U(2.W))))
  val fPc = Reg(lanesOf(UInt(32.W)))
  val fWord = Reg(lanesOf(new FetchWord))
  val fTaken = Reg(lanesOf(Bool()))
  val fMask = RegInit(0.U(width.W))
  val d = Reg(lanesOf(new Decoded))
  val dMask = RegInit(0.U(width.W))
  val dispatch = Reg(lanesOf(new Renamed(p)))
  val dispatchMask = RegInit(0.U(width.W))
  val blockedRob = dispatchMask.orR && count === rows.U && !promised
  val storeHold = if (splitStores) Wire(Bool()) else false.B
  val push = dispatchMask.orR && !blockedRob && !storeHold && !flush
  fp.foreach { port =>
    port.row := tail
    port.words := VecInit(dispatch.map(_.decoded.op.inst))
    port.mask := bits(lanes.map(i => push && dispatchMask(i) && fpWord(port.words(i))))
  }
  if (turnover || solo) {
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
  val headWriters = lanes.map(i => accept(i) && bank(i).result.rd =/= 0.U)
  val returned = PopCount(headWriters ++ adjacent.toSeq.flatMap(_.init.map(r => r.valid && r.rd.orR)))
  if (splice) {
    assert((headAccepted +& PopCount(joined.get)) <= width.U)
    assert(PopCount(io.retire.map(_.valid)) === headAccepted +& PopCount(joined.get))
  }
  val running = if (drain) Some(RegInit(true.B)) else None
  val shortage = if (drain) Some(Wire(Bool())) else None
  val freeCount = if (stagedCut) {
    // 32 committed names, at most one per ROB slot, two four-wide
    // pre-dispatch registers and one delayed release group. Even at
    // that bound another four candidates exist. The actual free bitmap
    // still selects destinations; this removes just the credit recurrence.
    assert(PopCount(free) >= width.U && returned === PopCount(released))
    shortage.get := false.B
    width.U
  } else if (retimed) {
    val capacity = phys - 32
    val credits = RegInit(capacity.U(log2Ceil(capacity + 1).W))
    val requested = PopCount(lanes.map(i => dMask(i) && d(i).op.writes))
    val debit = running.getOrElse(!blockedRob && credits >= width.U && !halted) && !storeHold
    val take = if (checkpoint) debit && !repair else debit
    val taken = Mux(take, requested, 0.U)
    val returnedNow = if (drain) RegNext(returned, 0.U) else returned
    val next = credits + returnedNow - taken
    credits := Mux(fullFlush, capacity.U, next)
    // Rebuild from the live post-cut writers before this edge's commits.
    // Their returned names and credits will both arrive next cycle.
    if (checkpoint) when(restore) { credits := capacity.U - restoreCount.get }
    shortage.foreach(_ := next < width.U)
    assert(credits === PopCount(free) && returned === PopCount(released))
    credits
  } else PopCount(free)
  val blockedPrf = dMask.orR && freeCount < width.U
  val permitted = !blockedRob && !blockedPrf && !halted
  val advance = running.getOrElse(permitted) && !storeHold
  if (drain) assert(running.get === permitted)

  // A WB correction is a fetch hint, never authority to commit. Choose
  // one port and hold the address at the instruction port. The first
  // such hint can be younger than a delayed redirect or fault. Keep
  // draining the original window with no new instructions from this PC.
  val wbCorrection = if (steer) Some(Wire(lanesOf(Bool()))) else None
  val destinations = if (steer) Some(Wire(lanesOf(UInt(32.W)))) else None
  val parked = if (steer) RegInit(false.B) else false.B
  val sampleFetch = if (steer) advance || parked else advance
  val rawMiss = if (stagedCut) Some(Wire(lanesOf(Bool()))) else None
  val rawBranch = if (stagedCut) Some(Wire(lanesOf(Bool()))) else None
  val prefixRows = if (stagedCut) Some(Wire(lanesOf(UInt(entries.W)))) else None
  val correctRows = if (checkpoint) Some(Wire(lanesOf(UInt(rowBits.W)))) else None
  val correctStore = if (checkpoint) Some(Wire(lanesOf(UInt(slotBits.W)))) else None
  val conditional = if (checkpoint) Some(Wire(lanesOf(Bool()))) else None
  val correctionTickets = if (rejoin) Some(Wire(lanesOf(UInt((slotBits+1).W)))) else None
  val storeAtCut = if (checkpoint) Some(Wire(UInt(slotBits.W))) else None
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
    val nextFull = if (turnover || solo) Mux(count === rows.U, !pop || push,
      count === (rows-1).U && push && !pop)
    else !pop && (count === rows.U || (count === (rows-1).U && push))
    val nextDispatch = Mux(advance, renameMask.orR, dispatchMask.orR && !push)
    val nextDecode = Mux(advance, fMask(0), dMask.orR)
    val stall = (nextFull && !popTwo && nextDispatch && !nextPromise) || (nextDecode && shortage.get)
    running.get := !halted && !stopping.get && (cleanup || !stall)
    if (checkpoint) when(repair) { running.get := true.B }
  }

  // The speculative top can guide a short subroutine before its call
  // retires. Only actual retirement updates the second copy. D7 cleanup
  // follows the retiring miss by one edge, so restoration includes the
  // redirecting instruction, but excludes all wrong-path actions.
  val stack = if (returnDepth > 0) {
    val committedStack = RegInit(0.U.asTypeOf(new ReturnState(returnDepth)))
    val history = RegInit(0.U.asTypeOf(new ReturnState(returnDepth)))
    val actions = lanes.map(i => ReturnHint.action(records(i).inst))
    val pops = lanes.map(i => accept(i) && actions(i)._1)
    val pushes = lanes.map(i => accept(i) && actions(i)._2)
    assert(PopCount(lanes.map(i => pops(i) || pushes(i))) <= 1.U)
    committedStack.update(pops.reduce(_ || _), pushes.reduce(_ || _),
      Mux1H(pushes, records.map(_.data(31, 2))))
    Some((committedStack, history))
  } else None
  val useStack = stack.map { case (_, history) =>
    lanes.map { i =>
      val ret = RegEnable(ReturnHint.canonical(io.fetch(i).inst) && !io.fetch(i).error, sampleFetch)
      ret && history.valid(0)
    }
  }
  // A predicted jump ends its packet. A missed JALR ends the retirement
  // prefix. Either way there can be at most one accepted JALR in a row.
  // Register the write before decoding its index. Even on cleanup an older
  // accepted jump trains once. Squashed, faulting and pending jumps never do.
  if (stackOnly) {
    // No fallback BTB in this control. The only predicted indirect
    // instruction is a canonical return with a valid top at prediction.
    val used = lanes.map(i => accept(i) && bank(i).fromStack.get)
    events.rasHit.get := used.reduce(_ || _)
    events.rasWrong.get := lanes.map(i => used(i) && miss(i)).reduce(_ || _)
    assert(PopCount(used) <= 1.U)
    for (i <- lanes) {
      when(used(i)) { assert(ReturnHint.canonical(records(i).inst)) }
    }
  }
  val indirect = if (btbEntries > 0) {
    val indexBits = log2Ceil(btbEntries)
    val train = lanes.map(i => accept(i) && records(i).inst(6, 0) === RiscvOpcodes.JALR)
    val hit = lanes.map(i => train(i) && bank(i).indirectHit.get)
    if (returnDepth > 0) {
      val ras = lanes.map(i => train(i) && bank(i).fromStack.get)
      events.rasHit.get := ras.reduce(_ || _)
      events.rasWrong.get := lanes.map(i => ras(i) && miss(i)).reduce(_ || _)
      for (i <- lanes) {
        when(ras(i)) { assert(!hit(i) && ReturnHint.canonical(records(i).inst)) }
      }
    }
    assert(PopCount(train) <= 1.U)
    events.btbHit.get := hit.reduce(_ || _)
    events.btbWrong.get := lanes.map(i => hit(i) && miss(i)).reduce(_ || _)
    val write = RegNext(train.reduce(_ || _), false.B)
    val source = RegNext(Mux1H(train, records.map(_.pc)))
    val dest = RegNext(Mux1H(train, bank.map(_.result.target)))
    val index = source(indexBits + 1, 2)
    val valid = RegInit(VecInit(Seq.fill(btbEntries)(false.B)))
    val tags = Reg(Vec(btbEntries, UInt((30 - indexBits).W)))
    val targets = Reg(Vec(btbEntries, UInt(30.W)))
    when(write) {
      assert(!source(1, 0).orR && !dest(1, 0).orR)
      valid(index) := true.B
      tags(index) := source(31, indexBits + 2)
      targets(index) := dest(31, 2)
    }
    // Read the four consecutive word indices in IF. Register the full tag,
    // validity and target together, then compare with the actual lane PC
    // in decode. A stalled packet holds the sampled prediction across writes.
    Some(lanes.map { i =>
      val select = pc(indexBits + 1, 2) + i.U
      val tag = RegEnable(tags(select), advance)
      val saved = RegEnable(targets(select), advance)
      val present = RegEnable(valid(select), advance)
      // The first map made fWord -> JALR recognition -> priority -> PC
      // critical. Move the type check to IF beside the tag lookup.
      def appliesTo(w: FetchWord): Bool =
        w.inst(6, 0) === RiscvOpcodes.JALR && w.inst(14, 12) === 0.U && !w.error
      val applies = if (classifyInFetch) {
        val sampled = RegEnable(appliesTo(io.fetch(i)), advance)
        when(fMask(i)) { assert(sampled === appliesTo(fWord(i))) }
        sampled
      } else appliesTo(fWord(i))
      val matched = present && tag === fPc(i)(31, indexBits + 2) && applies
      (matched, Cat(saved, 0.U(2.W)))
    })
  } else None

  val predict = Wire(lanesOf(Bool()))
  val fetchMask = Wire(lanesOf(Bool()))
  val target = Wire(lanesOf(UInt(32.W)))
  var sequential: Bool = true.B
  for (i <- lanes) {
    val addr = fetchBase + (4 * i).U
    // Predict from the registered packet. A predicted transfer discards
    // one sequential fetch unless the port is retargeted. Keep counters and the update point unchanged.
    val inst = io.fetch(i).inst
    val jal = inst(6, 0) === RiscvOpcodes.JAL
    val branch = inst(6, 0) === RiscvOpcodes.BRANCH
    fetchMask(i) := sequential
    val prediction = if (drain) {
      // Rotate the lookup wiring by a constant lane displacement.
      // No lane waits for a PC increment before reading its counter.
      // Express the rotation as a balanced indexed read. Reducing
      // all 64 masked bits produced a serial OR chain in the mapper.
      val banks = VecInit((0 until directionSize/8).map { j =>
        VecInit((0 until 8).map(k => counters((8*j + k + i) % directionSize)(1)))(fetchBase(4, 2))
      })
      val prediction = banks(fetchBase(directionHi, 5))
      assert(prediction === counters(addr(directionHi, 2))(1))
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
      val left = fetchBase ^ displacement ^ bias
      val right = (((fetchBase & displacement) | ((fetchBase | displacement) & bias)) << 1)(31, 0)
      val pieces = Wire(Vec(4, UInt(8.W)))
      var carry: Bool = false.B
      for (k <- 0 until 4) {
        val a = left(8*k+7, 8*k)
        val b = right(8*k+7, 8*k)
        val zero = RegEnable(a +& b, sampleFetch)
        val one = RegEnable((Cat(a, true.B) +& Cat(b, true.B))(9, 1), sampleFetch)
        val chosen = Mux(carry, one, zero)
        pieces(k) := chosen(7, 0)
        carry = chosen(8)
      }
      if (stackOnly) {
        val use = useStack.get(i)
        predict(i) := sequential && fMask(i) && (fTaken(i) || use)
        target(i) := Mux(use, Cat(stack.get._2.words(0), 0.U(2.W)), pieces.asUInt)
      } else if (btbEntries > 0) {
        val (hit, address) = indirect.get(i)
        if (returnDepth > 0) {
          val use = useStack.get(i)
          predict(i) := sequential && fMask(i) && (fTaken(i) || hit || use)
          target(i) := Mux(use, Cat(stack.get._2.words(0), 0.U(2.W)), Mux(hit, address, pieces.asUInt))
        } else {
          predict(i) := sequential && fMask(i) && (fTaken(i) || hit)
          target(i) := Mux(hit, address, pieces.asUInt)
        }
      } else {
        predict(i) := sequential && fMask(i) && fTaken(i)
        target(i) := pieces.asUInt
      }
      val word = fWord(i).inst
      val disp = Mux(word(6, 0) === RiscvOpcodes.JAL, RiscvImmGen.immJ(word), RiscvImmGen.immB(word))
      when(fMask(i)) { assert(pieces.asUInt === fPc(i) + disp) }
    } else {
      predict(i) := sequential && direction
      target(i) := addr + displacement
    }
    sequential = sequential && !predict(i)
    val r = records(i)
    if (!localDirection) when(!drain.B && accept(i) && r.inst(6, 0) === RiscvOpcodes.BRANCH) {
      val idx = r.pc(7, 2)
      val cnt = counters(idx)
      counters(idx) := Mux(r.taken, Mux(cnt.andR, cnt, cnt + 1.U), Mux(cnt.orR, cnt - 1.U, cnt))
    }
    val decoded = Scalar.decode(fPc(i), fWord(i), zmmul)
    if (floating) {
      val w = fWord(i).inst
      val code = w(6,0)
      val fn = w(31,27)
      val csr = code === 115.U
      val fromX = code === 83.U && (fn === 26.U || fn === 30.U)
      val toX = csr || (code === 83.U && (fn === 20.U || fn === 24.U || fn === 28.U))
      val store = code === 39.U
      when(fpWord(w) && !fWord(i).error) {
        // The scalar ALU produces rs1 or the byte address. Integer results
        // from FP use the delayed load wakeup, never the ordinary EX bypass.
        decoded.cause := Cause.none
        decoded.useA := fromX || (csr && !w(14)) || store || code === 7.U
        decoded.useB := false.B
        decoded.c.regWrite := toX
        decoded.c.memRead := toX
        decoded.c.memWrite := store // supersedes preceding store for alias tracking
        decoded.c.aluSrc := true.B
        decoded.dec.imm := Mux(store, Cat(Fill(20,w(31)),w(31,25),w(11,7)),
          Mux(code === 7.U, Cat(Fill(20,w(31)),w(31,20)), 0.U))
      }
    }
    if (multiply.isDefined) {
      // The public decoder already assigns the register sources, destination
      // and AluOp. Relax the RV32I legality check only for a fetched product.
      when(isProduct(fWord(i).inst) && !fWord(i).error) { decoded.cause := Cause.none }
    }
    when(sampleFetch) {
      fPc(i) := addr
      fWord(i) := io.fetch(i)
      fTaken(i) := (if (drain) direction else predict(i))
    }
    when(advance) {
      d(i).op := decoded
      d(i).predicted := (if (drain) predict(i) else fTaken(i))
    }
  }
  if (drain) {
    // One row spans at most four distinct counter indices. Compute
    // saturating successors in place instead of reading the table
    // through four 64:1 muxes and broadcasting the result back.
    val train = lanes.map { i =>
      val enable = admitted(active(i) && done(i)) && trainable.get(i)
      assert(enable === (accept(i) && records(i).inst(6, 0) === RiscvOpcodes.BRANCH))
      enable
    }
    for (j <- 0 until directionSize) {
      val update = lanes.map(i => train(i) && records(i).pc(directionHi, 2) === j.U)
      val cnt = counters(j)
      val taken = Mux1H(update, records.map(_.taken))
      when(update.reduce(_ || _)) {
        val next = Mux(taken, Mux(cnt.andR, cnt, cnt + 1.U), Mux(cnt.orR, cnt - 1.U, cnt))
        if (localDirection) {
          val prior = histories.get(j)
          patterns.get(j)(prior) := next
          histories.get(j) := Cat(prior(0), taken)
        } else counters(j) := next
      }
      assert(PopCount(update) <= 1.U)
    }
  }
  // One four-word port. Predict B while A is being fetched, then
  // predict C on B's fetch while A is being decoded. The registered
  // base and fall-through are the checkpoint for a single tentative
  // successor. Only the authoritative packet prediction can admit B.
  val following = WireDefault(false.B)
  val retried = WireDefault(false.B)
  if (targetFetch) {
    fetchBase := Mux(sequential, pc, Mux1H(predict, target))
    when(sampleFetch && !sequential) {
      assert(PopCount(predict) === 1.U && !parked)
    }
  }
  def decodeNext = if (targetFetch) fetchBase + (4 * width).U
    else Mux(sequential, pc + (4 * width).U, Mux1H(predict, target))
  val fetchNext = WireDefault(0.U(32.W))
  val keepFetch = WireDefault(false.B)
  if (routes > 0) {
    val bits = log2Ceil(routes)
    def index(x: UInt): UInt = x(bits + 1, 2)
    def key(x: UInt): UInt = x(31, bits + 2)
    val routeLive = RegInit(VecInit(Seq.fill(routes)(false.B)))
    val routeKey = Reg(Vec(routes, UInt((30 - bits).W)))
    val routeDest = Reg(Vec(routes, UInt(30.W)))
    val hit = routeLive(index(pc)) && routeKey(index(pc)) === key(pc)
    val ahead = Mux(hit, Cat(routeDest(index(pc)), 0.U(2.W)), pc + 16.U)
    val fall = RegEnable(pc + 16.U, sampleFetch)
    val next = Mux(sequential, fall, Mux1H(predict, target))
    val retry = fMask(0) && pc =/= next
    fetchNext := Mux(retry, next, ahead)
    keepFetch := !retry
    following := advance && !flush && !parked && fMask(0) && !sequential && !retry
    retried := advance && !flush && !parked && retry

    // A packet beginning at a misaligned target may be fetched, but
    // cannot retire. Store only the actual committed transfer. A row
    // that completes by falling through clears its own stale route.
    val transfers = lanes.map(i => accept(i) && records(i).taken)
    val exits = transfers.reduce(_ || _)
    val selected = PriorityEncoderOH(accept.asUInt)
    val source = RegNext(Mux1H(selected, records.map(_.pc)))
    val bias = RegNext(OHToUInt(selected))
    val routeBase = RegNext(source(31, 2) - bias)
    val routeTarget = RegNext(RegNext(Mux1H(transfers, bank.map(_.result.target(31, 2)))))
    val learn = RegNext(RegNext(pop || exits, false.B), false.B)
    val jump = RegNext(RegNext(exits, false.B), false.B)
    val origin = Cat(routeBase, 0.U(2.W))
    val idx = index(origin)
    when(learn && (jump || routeKey(idx) === key(origin))) {
      routeLive(idx) := jump
      routeKey(idx) := key(origin)
      routeDest(idx) := routeTarget
    }
    assert(PopCount(transfers) <= 1.U)
    when(advance && fMask(0) && !flush && !parked) {
      assert(fall === fPc(0) + 16.U)
      assert(Mux(keepFetch, pc, fetchNext) === next)
    }
  } else if (blockStudy) {
    fetchNext := decodeNext
    keepFetch := sequential
  }
  // An unavailable fetch port inserts a bubble only at the input.
  // The predicted target of the previous packet takes priority even
  // when another hart is fetching. Suppressed sequential words are dead.
  link.foreach(_.fetchRequest := advance && !flush && sequential)
  when(advance) {
    if (shared) {
      val sequentialPc = Mux(link.get.fetchGrant, pc + (4 * width).U, pc)
      pc := Mux(sequential, sequentialPc, Mux1H(predict, target))
    } else {
      pc := (if (blockStudy) fetchNext else decodeNext)
    }
    if (drain) {
      fMask := Fill(width, link.map(_.fetchGrant).getOrElse(if (blockStudy) keepFetch else if (targetFetch) true.B else sequential))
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

  if (steer) {
    // The lowest numbered requesting lane wins this *hint* arbitration.
    // Retirement still chooses the unique oldest correction. On a mismatch
    // its PC takes the normal cold path. An older trap never admits a word.
    val select = PriorityEncoderOH(wbCorrection.get.asUInt)
    // Do not signal a younger repair on the same edge as an older
    // trap or an unhandled retiring miss. Cleanup follows on the next edge.
    val olderStop = if (checkpoint)
      fault.asUInt.orR || (miss.asUInt.orR && !events.repairedMiss.get) else false.B
    val launch = select.orR && !parked && !olderStop
    val reuse = commitRedirect && parked && pc === recoveryPc
    if (checkpoint) {
      // The branch completed on the preceding edge. The retirement
      // snapshot cannot have consumed it yet. Use one unambiguous WB
      // request. Simultaneous corrections, a second hint during restore,
      // and indirect misses retain the ordered fallback from Ahead.
      val requests = wbCorrection.get.asUInt
      val oneBranch = PopCount(requests) === 1.U && (requests & conditional.get.asUInt).orR
      val winner = if (stagedCut) {
        val arm = RegNext(!cleanup && PopCount(rawMiss.get) === 1.U &&
          (rawMiss.get.asUInt & rawBranch.get.asUInt).orR, false.B)
        repair := arm && !parked && !cleanup && !restore
        veto.get := olderStop
        assert(visibleRepair === (launch && !cleanup && !restore && oneBranch))
        // The per-lane masks use the previous head. A row that
        // popped on the sampling edge may already hold a new packet.
        val poppedNow = Mux(pop, UIntToOH(head, rows), 0.U)
        val popped = RegNext(if (splice) poppedNow | Mux(popTwo, UIntToOH(head+1.U,rows), 0.U)
          else poppedNow, 0.U(rows.W))
        val gone = bits((0 until entries).map(k => popped(k / width)))
        prefixKeep.get := Mux1H(requests, prefixRows.get) & ~gone
        when(repair) {
          assert(PopCount(requests) === 1.U)
          for (i <- lanes; j <- rowsRange) {
            val tag = slot(j.U(rowBits.W), i)
            when(live(i)(j)) { assert(prefixKeep.get(tag) === (age(tag) <= age(cut))) }
          }
          when(olderStop) { pc := pc }
        }
        when(RegNext(repair && olderStop, false.B)) {
          assert(cleanup && !restore && !io.mem.valid && !accept.asUInt.orR)
        }
        requests
      } else {
        repair := launch && !cleanup && !restore && oneBranch
        select
      }
      cut := Cat(Mux1H(winner, correctRows.get), OHToUInt(winner))
      correctedPc := Mux1H(winner, destinations.get)
      storeAtCut.get := Mux1H(winner, correctStore.get)
      events.repair.get := visibleRepair
    }
    events.earlyParked.get := parked
    events.earlyUsed.get := reuse
    when(launch && !flush) {
      pc := Mux1H(select, destinations.get)
      fMask := 0.U
      parked := true.B
    }
    when(parked) {
      assert(!fMask.orR && !predict.asUInt.orR)
      when(!flush) {
        pc := pc
        fMask := 0.U
      }
    }
    when(flush) { parked := false.B }
    // Resample the four words and direction counters on cleanup. They
    // can enter decode only after cleanup has restored the committed
    // stack, maps and credits. No stale speculative data gets replayed.
    when(reuse) {
      assert(cleanup && !stopping.get && !accept.asUInt.orR && !io.mem.valid)
      pc := pc + (4 * width).U
      fMask := Fill(width, true.B)
    }
    val expected = RegEnable(recoveryPc, reuse)
    when(RegNext(reuse, false.B)) {
      assert(fMask.andR && fPc(0) === expected && !parked)
      assert(!dMask.orR && !dispatchMask.orR)
    }
  }

  // Push/pop exactly once for the winning predicted transfer. An
  // unpredicted indirect will redirect, then restore from retirement.
  // The source bit travels with the prediction for event attribution.
  val stackRows = stack.map { case (committedStack, history) =>
    val hints = lanes.map(i => ReturnHint.action(fWord(i).inst))
    val pops = lanes.map(i => predict(i) && hints(i)._1)
    val pushes = lanes.map(i => predict(i) && hints(i)._2)
    when(advance) {
      history.update(pops.reduce(_ || _), pushes.reduce(_ || _),
        Mux1H(pushes, fPc.map(pc => pc(31, 2) + 1.U)))
    }
    when(cleanup) { history := committedStack }
    val use = lanes.map(i => predict(i) && useStack.get(i)).reduce(_ || _)
    val decodeUse = RegEnable(use, advance)
    val held = RegEnable(RegEnable(decodeUse, advance), advance)
    val rowsUsed = Reg(Vec(rows, Bool()))
    when(push) { rowsUsed(tail) := held }
    rowsUsed
  }

  if (checkpoint) {
    // A conditional never changes link history. An earlier predicted
    // transfer would have ended this packet. Restore the stack as it
    // stood on entry, even when a later slot predicted a call or return.
    val history = stack.get._2
    val before = RegEnable(RegEnable(RegEnable(history, advance), advance), advance)
    val checkpoints = Mem(rows, new ReturnState(returnDepth))
    when(push) { checkpoints(tail) := before }
    val saved = RegEnable(checkpoints(cut(slotBits-1, log2Ceil(width))), repair)
    when(restore) { history := saved }
  }

  // Only one predicted transfer can survive packet truncation. Save the
  // exact selected word address once per row, through the same three
  // enables as decode, reservation and dispatch. Never re-read a BTB
  // entry at resolution; another committed instruction may have changed it.
  val predictedRows = if (btbEntries > 0 || stackOnly) {
    val rowTargets = Reg(Vec(rows, UInt(30.W)))
    val selected = Mux1H(predict, target)(31, 2)
    val decoded = RegEnable(selected, advance)
    val reserved = RegEnable(decoded, advance)
    val dispatchTarget = RegEnable(reserved, advance)
    when(push) { rowTargets(tail) := dispatchTarget }
    assert(PopCount(predict) <= 1.U)
    Some(rowTargets)
  } else None

  // Match in reservation. Preserve the packet across both front-end
  // enables. The live dispatch mask excludes wrong-path and stale words.
  val indexedPairs = if (indexed) Some(lanes.tail.map { i =>
    val a = d(i-1).op
    val b = d(i).op
    val matched = dMask(i-1) && dMask(i) && a.cause === Cause.none && b.cause === Cause.none &&
      IndexedPair.encoding(a.inst, b.inst)
    when(matched) { assert(b.pc === a.pc + 4.U && a.writes && b.writes && b.c.memRead) }
    RegEnable(RegEnable(matched, advance), advance)
  }) else None

  // D7-F. Form target and link over reservation and rename.
  // A stall holds both registers
  // with their original words. The dispatch mask kills stale plans.
  // Fetch always constructs consecutive PCs within a row. Never look
  // into the next row, even if its first PC happens to match.
  val linkPlans = if (fusion) Some(lanes.map { i =>
    val next = WireDefault(0.U.asTypeOf(new LinkPlan))
    if (i > 0) {
      val u = d(i-1).op
      val j = d(i).op
      val valid = dMask(i-1) && dMask(i) && u.cause === Cause.none && j.cause === Cause.none &&
        CallPair.encoding(u.inst, j.inst)
      when(valid) { assert(j.pc === u.pc + 4.U && u.writes && j.writes) }
      val fromPc = u.inst(6, 0) === RiscvOpcodes.AUIPC
      val pcBase = Mux(fromPc, u.pc, 0.U)
      if (splitTarget) {
        // F2. Use reservation for two parallel sums. The signed low
        // result spans -2048..6142, so bits 13:12 encode -1, 0 or +1.
        // Only that page correction crosses into the high adder at rename.
        val hi = RegEnable(pcBase(31, 12) + u.inst(31, 12), advance)
        val lo = RegEnable(Cat(0.U(2.W), pcBase(11, 0)) +
          Cat(Fill(2, j.inst(31)), j.inst(31, 20)), advance)
        val delta = Cat(Fill(19, lo(13)), lo(12))
        next.target := Cat(hi + delta, lo(11, 1), false.B)
      } else {
        val base = pcBase + Cat(u.inst(31, 12), 0.U(12.W))
        val word = renameOps(i).op.inst
        val target = RegEnable(base, advance) + Cat(Fill(20, word(31)), word(31, 20))
        next.target := Cat(target(31, 1), false.B)
      }
      next.valid := RegEnable(valid, advance) && renameMask(i-1) && renameMask(i)
      next.link := renameOps(i).op.pc + 4.U
    }
    RegEnable(next, advance)
  }) else None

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
  // Compare the registered grant tags with all sources while reading
  // the scoreboard. This keeps grant priority out of the busy-bit D cone.
  val relayTags = if (tagMatch) Some(Wire(lanesOf(UInt(tagBits.W)))) else None
  val relayValid = if (tagMatch) Some(Wire(lanesOf(Bool()))) else None
  // Do not drive all busy flops directly from two EX2 store searches.
  // Bypass the registered permission in the same scoreboard lookup
  // where the old combinational clear would first have been visible.
  val returnedNames = if (splitPermission) Some(Wire(Vec(loadPorts, UInt(tagBits.W)))) else None
  val lateClear = returnedNames.map(_.map(t => bit(t, t.orR)).reduce(_ | _))
  val occupied = lateClear.map(mask => busy & ~mask).getOrElse(busy)
  def available(source: UInt): Bool = {
    if (!tagMatch) !occupied(source)
    else !occupied(source) || lanes.map(i =>
      relayValid.get(i) && relayTags.get(i) === source).reduce(_ || _)
  }

  // Store tickets modulo twice the ROB capacity. Equality is unambiguous
  // because a live load blocks retirement of every younger store. Even
  // unresolved stores are counted. A fault resets both counters on cleanup.
  val storesBefore = if (probeLoads || privateLoads) {
    val sent = RegInit(0.U((slotBits + 1).W))
    val retired = retiredStore.getOrElse(RegInit(0.U((slotBits + 1).W)))
    val stores = lanes.map(i => dispatchMask(i) && dispatch(i).decoded.op.c.memWrite)
    val tickets = lanes.map(i => if (i == 0) sent else sent + PopCount(stores.take(i)))
    storeQueue.foreach { q =>
      storeHold := ((sent - retired) +& PopCount(stores)) > storeDepth.U
      assert(sent - retired === q.occupancy)
      for (i <- lanes) {
        q.reserve(tickets(i), dispatch(i).decoded.op.inst(13,12), push && stores(i))
      }
      correctionTickets.foreach { tickets =>
        // A conditional never allocates a store ticket. Roll back the
        // speculative tail, never the independently retiring head.
        val atBranch = Mux1H(wbCorrection.get, tickets)
        q.rewind(atBranch, repair)
        when(repair) { sent := atBranch }
      }
      q.release((accept.asUInt & bits(bank.map(_.result.store))).orR, cleanup)
    }
    when(push) { sent := sent + PopCount(stores) }
    when((accept.asUInt & bits(bank.map(_.result.store))).orR) { retired := retired + 1.U }
    when(cleanup) { sent := 0.U; retired := 0.U }
    assert((sent - retired) <= entries.U)
    Some((tickets, retired))
  } else None

  // A local multiplier takes more stages than the ordinary ALU. Reserve
  // exactly its future WB slot in this lane. Dense products can still
  // issue on consecutive edges. A short operation cannot collide with one.
  val laneLaunch = if (localProducts) Some(Wire(lanesOf(Bool()))) else None
  // Link only an adjacent, valid low MUL and ADD in one renamed
  // packet. The ADD retains its own physical name and ROB entry.
  val linkReady = compound.map(_ => Wire(lanesOf(UInt(rows.W))))
  val selectedLink = compound.map(_ => Wire(lanesOf(Bool())))
  val storeParts = if (splitStores) Some(Wire(lanesOf(Vec(2, UInt(rows.W))))) else None
  val partialGrant = if (splitStores) Some(Wire(lanesOf(UInt(rows.W)))) else None
  // Pulse64 preclassifies the short result at insertion. A zero tag
  // never names a physical destination. Products, loads (including
  // denied reads), store fragments and empty grants advertise zero.
  val pulseName = if (holdPulse) Some(Reg(Vec(width, Vec(rows, UInt(tagBits.W))))) else None
  val pulse = if (holdPulse) Some(RegInit(VecInit(lanes.map(_ => 0.U(tagBits.W))))) else None
  // A private read accepted in EX2 writes its physical file in WB.
  // Let the consumer select in WB and read the updated file one edge
  // later. Keep permission, alias and response checks out of select.
  val responseTags = if (responseWake) Some(Wire(Vec(loadPorts, UInt(tagBits.W)))) else None
  // Reserve the dependent bank at the address stage. Only loads and
  // conditional branches may consume a tentative value. Neither broadcasts
  // an ALU pulse, launches a product, nor updates a store before validation.
  val previewTags = if (predictLoad) Some(Wire(lanesOf(UInt(tagBits.W)))) else None
  val previewRR = previewTags.map(_.map(t => RegNext(t, 0.U)))
  val readOK = previewTags.map(_ => Wire(Vec(loadPorts, Bool())))
  val readValue = previewTags.map(_ => Wire(Vec(loadPorts, UInt(32.W))))
  // A provisional integer may not broadcast the one-edge promise.
  // Replace it at EX1, after validation, on a separate result tag.
  val deferred = if (leadInteger) Some(Wire(lanesOf(UInt(tagBits.W)))) else None
  val tentatives = if (leadInteger) Some(Wire(lanesOf(UInt(rows.W)))) else None
  val cancelRead = previewTags.map(_ => Wire(lanesOf(Bool())))
  val loadRows = if (paceLoads) Some(Wire(lanesOf(UInt(rows.W)))) else None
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
    pulseName.foreach { names =>
      val op = put.u.decoded.op
      when(insert) {
        names(i)(tail) := Mux(op.writes && !op.c.memRead && !isProduct(op.inst), put.u.dest, 0.U)
      }
    }
    put.origin.foreach(_ := i.U)
    put.precedingStore := previous
    put.fragment.foreach(_ := 0.U)
    put.priorStores.foreach(_ := storesBefore.get._1(i))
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

    // Use an otherwise idle issue port for a single ready half. The
    // pending store stays live. The other half becoming ready permits
    // normal execution, with one result, one commit and one port write.
    if (splitStores) {
      val stores = RegInit(0.U(rows.W))
      val sentPart = RegInit(0.U(rows.W))
      val add = Mux(insert, UIntToOH(tail, rows), 0.U)
      stores := (stores & ~add) | Mux(put.u.decoded.op.c.memWrite, add, 0.U)
      sentPart := (sentPart | partialGrant.get(i)) & ~add
      val tryPart = stores & pending(i) & ~sentPart
      for ((source,k) <- Seq(srcA,srcB).zipWithIndex) {
        storeParts.get(i)(k) := tryPart & RegNext(pending(i) & bits(source.map(available)), 0.U(rows.W))
      }
    }
    val awake = pending(i) & bits(rowsRange.map(j => available(srcA(j)) && available(srcB(j))))
    // A sampled grant candidate must still be pending. A row whose
    // pending bit fell cannot be reallocated until after retirement.
    if (localProducts) {
      val sampled = if (!fastInteger) pending(i) & RegNext(awake, 0.U(rows.W))
      else {
        // Keep the normal sampled intervals for memory and M4. An RR
        // promise can replace either or both sources on this grant. A new
        // occupant cannot inherit a ready bit from an earlier row owner.
        val canRetry = previewTags.map { _ =>
          val consumers = Reg(Vec(rows, Bool()))
          val op = put.u.decoded.op
          when(insert) {
            val integer = op.writes && !op.c.memRead && !isProduct(op.inst)
            consumers(tail) := op.c.memRead || op.c.branch || (leadInteger.B && integer)
          }
          consumers.asUInt
        }
        def anticipates(t: UInt): Bool =
          t.orR && previewTags.get.map(_ === t).reduce(_ || _)
        tentatives.foreach(_(i) := bits(rowsRange.map(j =>
          anticipates(srcA(j)) || anticipates(srcB(j)))))
        def sourceMask(tags: Vec[UInt], incoming: UInt): UInt = {
          val known = RegNext(pending(i) & bits(tags.map(available)), 0.U(rows.W))
          // With full throughput after a one-clock RAW, the next packet
          // can be entering a vacant row on the RR announcement itself.
          // Its allocation is already reflected in busy. Sample the new
          // tag, never the previous occupant's. A stall cannot fabricate
          // an arrival and a squash clears pending before it can issue.
          def promised(t: UInt): Bool = if (holdPulse)
            (pulse.get.toSeq ++ responseTags.toSeq.flatMap(_.toSeq) ++ deferred.toSeq.flatMap(_.toSeq)).map(_ === t).reduce(_ || _)
          else lanes.map(j => relayValid.get(j) && relayTags.get(j) === t).reduce(_ || _)
          // Launch64 samples every new source. Pulse64 bridges only a
          // short producer broadcast coinciding with this insertion.
          // Ordinary names still wait for the sampled scoreboard.
          val first = if (dispatchReady || holdPulse) {
            // A later product can arrive after the pulse has ended.
            // Check its renamed operands at insertion without advancing
            // independent loads ahead of an older address calculation.
            val hit = if (productReady)
              (incoming.orR && promised(incoming)) ||
                (isProduct(put.u.decoded.op.inst) && available(incoming))
            else if (holdPulse) incoming.orR && promised(incoming)
            else available(incoming)
            RegNext(Mux(insert && hit, UIntToOH(tail, rows), 0.U), 0.U(rows.W))
          } else 0.U(rows.W)
          // Keep a validated late tag visible through the scoreboard sample.
          val bridge = deferred.map(v => RegNext(pending(i) &
            bits(tags.map(t => t.orR && v.map(_ === t).reduce(_ || _))), 0.U(rows.W)))
          val normal = known | first | bits(tags.map(t => !t.orR || promised(t))) |
            bridge.getOrElse(0.U)
          if (predictLoad) normal | (canRetry.get & bits(tags.map { t =>
            previewTags.get.map(_ === t).reduce(_ || _)
          })) else normal
        }
        pending(i) & sourceMask(srcA, put.u.a) & sourceMask(srcB, put.u.b)
      }
      val products = Reg(Vec(rows, Bool()))
      when(insert) { products(tail) := isProduct(put.u.decoded.op.inst) }
      productRows.get(i) := products.asUInt
      loadRows.foreach { mask =>
        val loads = Reg(Vec(rows, Bool()))
        when(insert) { loads(tail) := put.u.decoded.op.c.memRead }
        mask(i) := loads.asUInt
      }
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
    if (splice) when(popTwo) { suffix := (~0.U(rows.W) << afterPop)(rows-1,0) }
    when(cleanup) { suffix := ~0.U(rows.W) }
    assert(suffix === (~0.U(rows.W) << head)(rows-1, 0))
    def select(mask: UInt): UInt = {
      val upper = mask & suffix
      Mux(upper.orR, PriorityEncoderOH(upper), PriorityEncoderOH(mask))
    }
    // Each physical pipe admits one load per edge. With two reads,
    // banks 0/2 share port zero and 1/3 share port one. A denied bank
    // retains its row. The RAM itself can read any two addresses.
    val loadGrant = loadRows.map { mask =>
      val wanted = bits(lanes.map(i => (ready(i) & mask(i)).orR))
      (0 until loadPorts).map { port =>
        val priority = RegInit(UInt(width.W), ~0.U(width.W))
        val group = lanes.filter(_ % loadPorts == port).map(1 << _).sum
        val requests = if (loadPorts == 1) wanted else wanted & group.U(width.W)
        val upper = requests & priority
        val grant = Mux(upper.orR, PriorityEncoderOH(upper), PriorityEncoderOH(requests))
        when(requests.orR) { priority := ~(grant | (grant - 1.U)) }
        when(cleanup) { priority := ~0.U(width.W) }
        grant
      }.reduce(_ | _)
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
      val halves = storeParts.map(_(i))
      val fragment = halves.map(x =>
        Mux(!ready(i).orR && !stopGrant, select(x(0) ^ x(1)), 0.U(rows.W))).getOrElse(0.U(rows.W))
      val one = if (compound.isDefined) select(ready(i)) | join
        else if (splitStores) select(ready(i)) | fragment else select(ready(i))
      if (shared) {
        val eligible = ready(i).orR && !cleanup
        link.get.ready(i) := eligible
        issue(i) := link.get.grant(i)
      } else if (sharedProduct.isDefined) {
        val candidate = ready(i).orR && !cleanup
        requests.get(i) := candidate && isProduct(scheduled(i).u.decoded.op.inst)
        issue(i) := candidate && (!requests.get(i) || winner.get(i))
      } else if (paceLoads) {
        issue(i) := fragment.orR || (ready(i).orR && !stopGrant && (loadGrant.get(i) || !(one & loadRows.get(i)).orR))
      } else issue(i) := (ready(i).orR && !(if (checkpoint) flush else cleanup)) || coupled
      pulse.foreach { tags =>
        // Nonzero names belong only to uncontested fixed-latency ALU
        // producers. The full RR decode checks that invariant below.
        val announceNow = if (leadInteger) one & ~tentatives.get(i) else one
        tags(i) := Mux(stopGrant, 0.U, Mux1H(announceNow, pulseName.get(i)))
      }
      scheduled(i) := Mux1H(one, rowsRange.map(j => queues(i)(j.U(rowBits.W))))
      partialGrant.foreach(_(i) := fragment)
      scheduled(i).fragment.foreach(_ := bits(halves.get.map(mask => (fragment & mask).orR)))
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
      // Losing arbitration must never dequeue an instruction.
      // Qualify each row locally. Avoid selecting the load bit, then
      // broadcasting a late bank issue bit back into every pending entry.
      granted(i) := (if (paceLoads) {
        val take = one & ~fragment & (~loadRows.get(i) | Fill(rows, loadGrant.get(i)))
        if (rejoin) Mux(repair, 0.U, take) else take
      }
        else if (sharedProduct.isDefined) Mux(issue(i), one, 0.U)
        else link.map(port => Mux(port.grant(i), one, 0.U)).getOrElse(if (checkpoint) Mux(repair, 0.U, one) else one))
      if (localProducts) {
        // The RAM arbiter can never deny a product.
        laneLaunch.get(i) := (if (paceLoads) !stopGrant else issue(i)) &&
          ((one & productRows.get(i)).orR || coupled)
        if (paceLoads) {
          when(!cleanup) { assert((granted(i) | fragment) === Mux(issue(i), one, 0.U)) }
          assert(!laneLaunch.get(i) || issue(i))
        }
        when(issue(i)) {
          assert(laneLaunch.get(i) === (isProduct(scheduled(i).u.decoded.op.inst) || coupled))
        }
      }
      when(issue(i)) {
        assert(PopCount(one) === 1.U && (coupled || fragment.orR || scheduled(i).row === oldest(ready(i), head)))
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

  // Read-stage arbitration for one speculative RAM beat. Other loads
  // retain their normal queue entries and may finish on the ordered port.
  val ramLoad = if (privateLoads) Some(Wire(lanesOf(Bool()))) else None
  def readWinner(port: Int): UInt = {
    val group = lanes.filter(_ % loadPorts == port).map(1 << _).sum
    val candidates = if (loadPorts == 1) ramLoad.get.asUInt else ramLoad.get.asUInt & group.U(width.W)
    if (paceLoads) assert(PopCount(candidates) <= 1.U)
    // RR knows both grants. Send an unpaired even load down the
    // read-only pipeline rather than waiting for the demand-port mux in
    // EX2. With two grants the original parity assignment still applies.
    val pick = if (spareRead) {
      val other = ramLoad.get.asUInt & (~group & 15).U(width.W)
      if (port == 0) Mux(other.orR, candidates, 0.U)
      else Mux(candidates.orR, candidates, other)
    } else PriorityEncoderOH(candidates)
    RegNext(pick, 0.U(width.W))
  }
  val ramWinner = ramLoad.map(_ => readWinner(0))
  val secondWinner = load2.map(_ => readWinner(1))
  // Carry the physical assignment to EX2 for the provisional consumer.
  // A denied beat invalidates only consumers of that response.
  val movedRead = if (spareRead) Some(RegNext((secondWinner.get & 5.U).orR, false.B)) else None
  movedRead.foreach { moved =>
    dontTouch(moved)
    assert(!(ramWinner.get & secondWinner.get).orR)
    assert(PopCount(lanes.map(i => ramWinner.get(i))) <= 1.U &&
      PopCount(lanes.map(i => secondWinner.get(i))) <= 1.U)
    val primaryBusy = RegNext(ramWinner.get.orR, false.B)
    when(moved) { assert(!primaryBusy) }
  }
  val ramAddress = ramLoad.map(_ => Wire(lanesOf(UInt(32.W))))
  val ramEx = ramLoad.map(_ => Wire(lanesOf(new Scheduled(p))))
  val ramValid = ramLoad.map(_ => Wire(lanesOf(Bool())))
  val ramStore = ramLoad.map(_ => Wire(lanesOf(UInt(32.W))))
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
  // Both Relay variants can grant a consumer two clocks after its producer.
  // Its register read can overlap the producer's EX2 or WB. Compare
  // physical names in read, then use the corresponding WB or saved WB
  // result in EX1. A load remains busy through retirement.
  // Grant G, read G+1, arithmetic G+2. A dependent grant at G+1
  // captures a match in its read stage and consumes the registered
  // EX1 value at G+3. EX2 and WB are still the sole architectural path.
  val shortName = if (fastInteger) Some(Wire(lanesOf(UInt(tagBits.W)))) else None
  val shortValid = if (fastInteger) Some(Wire(lanesOf(Bool()))) else None
  val shortData = if (fastInteger) Some(Wire(lanesOf(UInt(32.W)))) else None
  val savedWb = if (relay) results.map(r => RegNext(r.data)) else Seq.empty
  // Data from EX2 and the producer identity reach the consumer on
  // the same edge. A failed response invalidates that consumer in RR.
  def fromLoad(tag: UInt, port: Int): Bool = {
    def matches(group: Int) =
      lanes.filter(_ % loadPorts == group).map(j => previewRR.get(j) === tag).reduce(_ || _)
    if (spareRead) {
      val moved = movedRead.get
      tag.orR && (if (port == 0) matches(0) && !moved
        else Mux(moved, matches(0), matches(1)))
    } else tag.orR && matches(port)
  }
  def operand(tag: UInt, reading: Bool): UInt = {
    val file = RegEnable(prf(tag), reading)
    locally {
      def matches(s: Scheduled, valid: Bool): Bool =
        valid && s.u.dest =/= 0.U && !s.u.decoded.op.c.memRead && s.u.dest === tag
      val earlyHits = if (fastInteger) lanes.map(i =>
        shortValid.get(i) && shortName.get(i) === tag) else Seq.empty
      val hits = lanes.map(i => matches(ex(i), exValid(i))) ++
        lanes.map(i => matches(atWb(i), wbValid(i))) ++ earlyHits ++
        readOK.toSeq.flatMap(_ => (0 until loadPorts).map(port => fromLoad(tag, port)))
      val select = Reg(UInt(hits.size.W))
      select := bits(hits)
      when(reading && !cleanup) { assert(PopCount(hits) <= 1.U) }
      Mux1H((!select.orR) +: select.asBools, file +: (results.map(_.data).toSeq ++ savedWb ++ shortData.toSeq.flatMap(_.toSeq) ++
          readValue.toSeq.flatMap(_.toSeq)))
    }
  }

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
    link.foreach { port =>
      port.reading(i) := reading
      port.operands(i).op := read.u.decoded.op
      port.operands(i).a := prf(read.u.a)
      port.operands(i).b := prf(read.u.b)
    }
    val a = if (shared) 0.U else if (relay) operand(read.u.a, reading) else RegEnable(operand(read.u.a), reading)
    val b = if (shared) 0.U else if (relay) operand(read.u.b, reading) else RegEnable(operand(read.u.b), reading)
    val tentative = if (leadInteger) (0 until loadPorts).map { port =>
      fromLoad(read.u.a, port) || fromLoad(read.u.b, port)
    }.reduce(_ || _) else false.B
    val cancel = if (predictLoad) {
      val check = reading && !cleanup &&
        (read.u.decoded.op.c.memRead || read.u.decoded.op.c.branch ||
          (leadInteger.B && read.u.decoded.op.writes && !isProduct(read.u.decoded.op.inst)))
      val retry = check && (0 until loadPorts).map { port =>
        (fromLoad(read.u.a, port) || fromLoad(read.u.b, port)) && !readOK.get(port)
      }.reduce(_ || _)
      cancelRead.get(i) := retry
      when(retry) {
        assert(!relayValid.get(i) && live(i)(read.row) &&
          !pending(i)(read.row) && !complete(i)(read.row))
      }
      retry
    } else false.B
    val executing = RegNext(reading && retain(location(read, i)) && !cancel, false.B)
    previewTags.foreach { tags =>
      val decoded = Mux(executing && x.u.decoded.op.c.memRead, x.u.dest, 0.U)
      if (registerPreview) {
        // Decode and null the read tag on the RR side of the existing
        // register. A veto or squash must prevent the next reservation.
        val eligible = reading && retain(location(read, i)) && !cancel && read.u.decoded.op.c.memRead
        tags(i) := RegNext(Mux(eligible, read.u.dest, 0.U), 0.U)
        assert(tags(i) === decoded)
      } else tags(i) := decoded
    }
    if (privateLoads) {
      ramLoad.get(i) := reading && read.u.decoded.op.c.memRead
      if (!paceLoads) ramAddress.get(i) := a + x.u.decoded.op.dec.imm
      else {
        // I/S offsets are signed 12-bit values. Compute both possible
        // page crossings alongside the offset, before selecting the lane.
        val imm = x.u.decoded.op.dec.imm
        val offset = a(11,0) +& imm(11,0)
        val page = a(31,12)
        val adjacent = Mux(imm(11), page - 1.U, page + 1.U)
        val upper = Mux(offset(12) === imm(11), page, adjacent)
        ramAddress.get(i) := Cat(upper, offset(11,0))
        when(executing && x.u.decoded.op.memory) {
          assert(ramAddress.get(i) === a + imm)
        }
      }
      ramEx.get(i) := x
      ramValid.get(i) := (if (rejoin) executing && retain(location(x, i)) else executing)
      ramStore.get(i) := b
      storeQueue.foreach { q =>
        val part = x.fragment.get
        val store = executing && x.u.decoded.op.c.memWrite && !cleanup
        when(executing && part.orR) { assert(x.u.decoded.op.c.memWrite) }
        q.collect(x.priorStores.get, ramAddress.get(i), b, Mux(store, Mux(part.orR, part, 3.U), 0.U))
      }
    }
    if (sharedProduct.isDefined) {
      mulPorts.get(i) := reading && isProduct(read.u.decoded.op.inst)
      mulArgs.get(i) := Cat(prf(read.u.a), prf(read.u.b), read.u.decoded.op.c.aluOp)
    }
    // Carry the schedule tag through both arithmetic halves. A stale
    // partial result cannot survive recovery and target a reused ROB row.
    val (finishOp, finishing, result) = if (drain) {
      // Original D7 advertises at EX1. Relay uses grant. Tag moves
      // the scoreboard update to read and supplies the parallel match.
      val op = x.u.decoded.op
      val survives = if (checkpoint) retain(location(x, i)) else true.B
      if (relay) {
        val producer = if (tagMatch) read.u else scheduled(i).u
        val validProducer = if (tagMatch) reading && !tentative else issue(i)
        // A product occupies four execution stages. Its result can use
        // Relay's data network but never its short integer promise.
        val fixed = producer.decoded.op.writes && !producer.decoded.op.c.memRead &&
          (if (localProducts) !isProduct(producer.decoded.op.inst) else true.B)
        pulse.foreach { tags =>
          assert(tags(i) === Mux(validProducer && fixed, producer.dest, 0.U))
        }
        relayTags.foreach(_(i) := producer.dest)
        relayValid.foreach(_(i) := validProducer && fixed)
        if (!localProducts) announce.get(i) := bit(producer.dest, validProducer && fixed && !cleanup)
      } else if (!localProducts) {
        announce.get(i) := bit(x.u.dest, executing && op.writes && !op.c.memRead &&
          (if (checkpoint) survives else !cleanup))
      }
      if (shared) {
        val atFinish = RegNext(x)
        val valid = RegNext(executing && (if (checkpoint) survives else !cleanup), false.B)
        (atFinish, valid, link.get.result(i))
      } else {
        val parts = SlicedExecute.start(op, a, b)
        val partial = RegNext(parts)
        if (fastInteger) {
          val short = executing && op.writes && !op.c.memRead && !isProduct(op.inst)
          shortName.get(i) := x.u.dest
          shortValid.get(i) := short
          shortData.get(i) := RegNext(SlicedExecute.finish(parts, false.B).data)
          when(RegNext(short && (if (rejoin) survives else !cleanup), false.B)) {
            assert(exValid(i) && shortData.get(i) === exResult(i).data)
          }
        }
        val atFinish = RegNext(x)
        val valid = RegNext(executing && (if (checkpoint) survives else !cleanup), false.B)
        if (localProducts) {
          val normal = executing && op.writes && !op.c.memRead && (if (rejoin) survives else !cleanup)
          // iterate includes x at index 0, then one tag register per
          // internal data cut. The common WB capture completes M4.
          // A linked ADD uses its own RR and WB capacity but borrows the
          // previous bank's partial product. Both tags follow the long pipe.
          val isMul = isProduct(op.inst) || paired(x)
          val tags = Seq.iterate(x, laneStages)(u => RegNext(u))
          // Carry the original ROB identity through every M4 cut. Never
          // let a killed product wake or overwrite a reallocated name.
          val active = if (rejoin) tags.init.scanLeft(executing && isMul) { (valid, tag) =>
            RegNext(valid && retain(location(tag, i)), false.B)
          } else Seq.iterate(executing && isMul, laneStages)(advanceValid)
          val short = valid && !isProduct(atFinish.u.decoded.op.inst) && !paired(atFinish) &&
            !atFinish.fragment.map(_.orR).getOrElse(false.B)
          val long = active.last
          assert(!(short && long))
          // The registered product first becomes visible in WB. Promise
          // operands three edges earlier: sample, grant, then RR with bypass.
          // A simultaneous ALU promise is an independent mask. The ordinary
          // two-edge announcement remains the exact WB-port assertion below.
          def promise(k: Int): UInt = {
            val u = tags(k).u
            bit(u.dest, active(k) && u.decoded.op.writes &&
              (if (rejoin) retain(location(tags(k), i)) else !cleanup))
          }
          val alu = bit(x.u.dest, normal && !isMul)
          // The ALU and an older product may announce two distinct names
          // together. Check the shared write port at EX1 distance for both.
          val shortWake = if (tagMatch) bit(read.u.dest, relayValid.get(i) && !cleanup) else alu
          val later = deferred.map { ports =>
            // A tentative ALU must survive both the load veto and the cut.
            // Never release the destination of a discarded instruction.
            val active = RegNext(tentative, false.B) && shortValid.get(i) &&
              (if (rejoin) survives else !cleanup)
            ports(i) := Mux(active, x.u.dest, 0.U)
            bit(x.u.dest, active)
          }
          laneWake.get(i) := shortWake | promise(laneStages - 3) | later.getOrElse(0.U)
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
          bypassProduct.get(i) := RegNext(long && late.writes &&
            (if (rejoin) retain(location(tags.last, i)) else !cleanup), false.B)
          when(bypassProduct.get(i)) {
            assert(wbValid(i) && (isProduct(atWb(i).u.decoded.op.inst) || paired(atWb(i))) && atWb(i).u.dest.orR)
          }
          (Mux(long, tags.last, atFinish), short || long,
            Mux(long, value, SlicedExecute.finish(partial, io.byteWindow || fpWord(partial.op.inst))))
        } else if (multiply.isEmpty) {
          val value = SlicedExecute.finish(partial, io.byteWindow)
          if (zmmul) {
            // Match the existing EX1 announcement, squash and EX2 bypass tag.
            val product = ScalarProduct.split(op.inst, a, b, true.B)
            when(ScalarProduct.accepts(atFinish.u.decoded.op.inst)) { value.data := product }
          }
          (atFinish, valid, value)
        } else {
          val value = SlicedExecute.finish(partial, io.byteWindow)
          // Select at EX2 before both completion and the PRF write. No second
          // completion or independent product wakeup can outlive a squash.
          when(isProduct(atFinish.u.decoded.op.inst)) { value.data := product.get }
          (atFinish, valid, value)
        }
      }
    } else (x, executing, Scalar.execute(x.u.decoded.op, a, b, io.byteWindow, parallel = retimed, zmmul = zmmul))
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
    val headRemoved = Mux(accept(i), UIntToOH(head, rows), 0.U)
    val removed = if (splice) headRemoved | Mux(joined.get(i), UIntToOH(head + 1.U, rows), 0.U)
      else headRemoved
    // Write both results to their original slots, including two writes
    // into the same completion bank. The rows are necessarily distinct.
    val finished = lanes.map { j =>
      val home = atWb(j).origin.map(_ === i.U).getOrElse((i == j).B)
      Mux(wbLive(j) && home, UIntToOH(atWb(j).row, rows), 0.U(rows.W))
    }.reduce(_ | _)
    survivors(i) := live(i) & ~removed & keep(i)
    live(i) := survivors(i) | added
    if (fusion && i > 0) {
      // Only the upper word competes for issue. Reserve the adjacent
      // ROB slot and both real names. The prepared link is invisible
      // until the ALU word completes and the prefix can accept BOTH.
      val plan = linkPlans.get(i)
      val member = Mux(plan.valid, added, 0.U(rows.W))
      pending(i) := (pending(i) & ~granted(i) & keep(i)) | (added & ~member)
      complete(i) := (complete(i) & ~removed & keep(i)) | finished | member
      when(member.orR) {
        val u = dispatch(i)
        val op = u.decoded.op
        val entry = WireDefault(0.U.asTypeOf(new Completion(p)))
        entry.result.pc := op.pc
        entry.result.inst := op.inst
        entry.result.rd := op.dec.rd
        entry.result.data := plan.link
        entry.result.taken := true.B
        entry.result.target := plan.target
        entry.result.cause := Cause.none
        entry.dest := u.dest
        entry.old := u.old
        entry.miss := true.B // D7 always predicts sequential for JALR.
        entry.value := plan.link
        entry.foldedLink.get := true.B
        completion(i)(tail) := entry
        terminal.get(i)(tail) := true.B
        assert(dispatchMask(i-1) && !u.decoded.predicted)
        assert(!wbValid(i) || atWb(i).row =/= tail)
      }
    } else if (indexed && i > 0) {
      val folded = indexedPairs.get(i-1)
      val insert = Mux(folded, added, 0.U(rows.W))
      val meta = Wire(new IndexedSlot(p))
      meta.valid := folded && dispatchMask(i)
      meta.pc := dispatch(i).decoded.op.pc
      meta.inst := dispatch(i).decoded.op.inst
      meta.dest := dispatch(i).dest
      meta.old := dispatch(i).old
      when(push) { indexedSlots.get(i-1)(tail) := meta }
      when(insert.orR) {
        assert(dispatchMask(i-1) && dispatch(i).a === dispatch(i-1).dest)
        assert(!wbValid(i) || atWb(i).row =/= tail)
        terminal.get(i)(tail) := true.B
      }
      // The descriptor is ready, never the load value. Prefix selection
      // waits for the immediately preceding ADD before reading its address.
      // The load's physical name remains busy until the port responds.
      pending(i) := (pending(i) & ~granted(i) & keep(i)) | (added & ~insert)
      complete(i) := (complete(i) & ~removed & keep(i)) | finished | insert
    } else {
      // A canceled reservation consumed its issue slot, but has no EX1
      // validity. Return its live slot to ordinary age-ordered selection.
      val retry = if (leadInteger || splitPermission) {
        // A failed value is never executed. Hold the slot live until
        // the following edge to isolate permission from pending's fanout.
        val rejected = RegNext(if (rejoin) cancel && retain(location(read, i)) else cancel, false.B)
        Mux(rejected && !cleanup, UIntToOH(RegNext(read.row), rows), 0.U)
      } else if (predictLoad) Mux(cancel, UIntToOH(read.row, rows), 0.U) else 0.U
      pending(i) := (pending(i) & ~granted(i) & keep(i)) | added |
        (if (rejoin) retry & keep(i) else retry)
      complete(i) := (complete(i) & ~removed & keep(i)) | finished
    }
    assert((pending(i) & ~live(i)) === 0.U && (complete(i) & ~live(i)) === 0.U)
    assert((finished & ~live(i)) === 0.U)
  }
  if (retimed) { when(push) { lastStore := previous } } else { lastStore := previous }

  // A load owns its ROB slot through commit. Read the RAM in EX2 rather
  // than after the completion-array snapshot. The EX1 address is computed
  // independently from the ordinary two-stage ALU. Verify the two agree.
  def privateBeat(pick: UInt, secondary: Boolean): (UInt, UInt, UInt, UInt, UInt) = {
    val choice = Mux1H(pick, ramEx.get)
    val op = choice.u.decoded.op
    val ticket = choice.priorStores.get
    val outstanding = ticket - storesBefore.get._2
    val launched = (pick & ramValid.get.asUInt).orR && op.cause === Cause.none
    val addr = RegNext(Mux1H(pick, ramAddress.get))
    val inst = RegNext(op.inst)
    val select = RegInit(0.U(width.W))
    select := Mux(launched && !cleanup, pick, 0.U)
    val destination = RegNext(choice.u.dest)
    val clear = RegNext(outstanding === 0.U)
    val size = inst(13, 12)
    val aligned = !Mux(size(1), addr(1,0).orR, size(0) && addr(0))
    val local = addr(31,22) === "h200".U && addr(21,0) <= "h3ffffc".U
    // Steer the RAM address only. Do not put arbitration in series
    // with alignment, extension, mask generation or store data.
    val offset = Mux(io.byteWindow, 0.U, addr(1,0))
    val rawRead = (if (secondary) load2.get.data else io.mem.rdata) >> (offset << 3)
    def extend(raw: UInt): UInt = {
      val sx = !inst(14)
      MuxLookup(size, raw)(Seq(
        0.U -> Cat(Fill(24, sx && raw(7)), raw(7,0)),
        1.U -> Cat(Fill(16, sx && raw(15)), raw(15,0))))
    }

    // The ROB is the backing queue. Four associative recent-store records
    // (one per execution bank) cache a resolved address and data together.
    // An evicted, unknown or partially covering store forces ordered replay.
    // Never infer absence of a dependency from a cache miss.
    val (disjoint, cover, bytes) = if (splitStores) {
      val q = storeQueue.get
      // Compute the byte mask before the lane mux. Misaligned accesses
      // with older stores still require ordered service.
      val need = if (finishStores) Some(Mux1H(pick, lanes.map { i =>
        q.lanesFor(ramAddress.get(i), ramEx.get(i).u.decoded.op.inst(13,12))
      })) else None
      q.lookup(RegNext(ticket), addr, size, select.orR && !cleanup, Some(ticket), extend, need)
    } else if (storeLookup) {
      val valid = RegInit(VecInit(lanes.map(_ => false.B)))
      val tags = Reg(lanesOf(UInt((slotBits + 1).W)))
      val addresses = Reg(lanesOf(UInt(32.W)))
      val payload = Reg(lanesOf(UInt(32.W)))
      val sizes = Reg(lanesOf(UInt(2.W)))
      val matches = lanes.map { j =>
        val x = ramEx.get(j)
        val st = x.u.decoded.op
        val release = accept(j) && bank(j).result.store && tags(j) === storesBefore.get._2
        when(release) { valid(j) := false.B }
        when(ramValid.get(j) && st.c.memWrite && st.cause === Cause.none) {
          valid(j) := true.B
          addresses(j) := ramAddress.get(j)
          payload(j) := ramStore.get(j)
          sizes(j) := st.inst(13,12)
          tags(j) := x.priorStores.get
        }
        when(cleanup) { valid(j) := false.B }
        valid(j) && tags(j) === storesBefore.get._2
      }
      assert(PopCount(matches) <= 1.U)
      val known = RegNext(outstanding === 1.U && matches.reduce(_ || _))
      val addrSt = RegNext(Mux1H(matches, addresses))
      val sizeSt = RegNext(Mux1H(matches, sizes))
      val word = RegNext(Mux1H(matches, payload))
      val alignedSt = !Mux(sizeSt(1), addrSt(1,0).orR, sizeSt(0) && addrSt(0))
      val safe = known && aligned && alignedSt
      val sameWord = addrSt(31,2) === addr(31,2)
      val full = sizeSt === 2.U || (sizeSt === 1.U && size <= 1.U && addrSt(1) === addr(1)) ||
        (size === 0.U && addrSt(1,0) === addr(1,0))
      val raw = word >> ((addr(1,0) - addrSt(1,0)) << 3)
      (safe && !sameWord, safe && sameWord && full, extend(raw))
    } else (false.B, false.B, 0.U(32.W))

    // Port zero also carries ordered traffic. Port one has a separate
    // response and never substitutes for a faulting or device transaction.
    // A private read is discardable, but its wake and result must
    // belong to a surviving slot. A veto cannot kill an older read.
    val survivor = if (rejoin) lanes.map(i => select(i) && retain(location(ex(i), i))).reduce(_ || _)
      else select.orR
    val eligible = survivor && local && (io.byteWindow || aligned) &&
      !cleanup && !halted && permitPrivate.get
    val offer = eligible && (clear || disjoint || cover)
    val alignedAddress = Mux(io.byteWindow, addr, addr & "hfffffffc".U)
    val (sent, success) = if (secondary) {
      val port = load2.get
      port.valid := offer
      port.addr := alignedAddress
      (offer, offer && port.ready && !port.error)
    } else {
      privateRead.get := offer && !request.asUInt.orR
      when(privateRead.get) {
        io.mem.addr := alignedAddress
        assert(!io.mem.valid && !io.mem.mask.orR && !request.asUInt.orR)
      }
      (privateRead.get, privateRead.get && io.mem.ready && !io.mem.error)
    }
    val value = if (finishStores) Mux(RegNext(cover), bytes, RegNext(extend(rawRead)))
      else Mux(cover, bytes, extend(rawRead))
    val resolved = RegNext(Mux(success, select, 0.U), 0.U(width.W))
    val names = bit(destination, success && destination.orR)
    returnedNames.foreach { tags =>
      val t = RegNext(Mux(success, destination, 0.U), 0.U)
      tags(if (secondary) 1 else 0) := t
      assert(bit(t, t.orR) === RegNext(names, 0.U(phys.W)))
    }
    responseTags.foreach { tags =>
      val tag = RegNext(Mux(success, destination, 0.U), 0.U)
      tags(if (secondary) 1 else 0) := tag
      assert(bit(tag, tag.orR) === RegNext(names, 0.U(phys.W)))
    }
    when(sent) {
      assert(PopCount(select) === 1.U)
      for (i <- lanes) {
        when(select(i)) {
          assert(exValid(i) && exResult(i).load && exResult(i).data === addr)
          assert(ex(i).u.dest === destination && exResult(i).cause === Cause.none)
        }
      }
    }
    readOK.foreach { ready =>
      val port = if (secondary) 1 else 0
      ready(port) := success
      readValue.get(port) := value
      when(success) {
        assert(previewRR.get.zipWithIndex.map { case (t,i) =>
          select(i) && t === destination
        }.reduce(_ || _))
      }
    }
    val saved = if (finishStores) value else RegNext(value)
    (resolved, saved, names, value, Cat(eligible, !clear, disjoint, cover, success))
  }

  if (predictLoad) {
    val watchRamRetry = WireDefault(cancelRead.get.asUInt)
    dontTouch(watchRamRetry)
  }
  val rapid = if (privateLoads) {
    val (resolved, saved, names, value, state) = privateBeat(ramWinner.get, false)
    // Keep the trace address for EACH retiring load. A resolved load may
    // retire beside another load, a store or a simultaneous new RAM beat.
    // For two-row retirement report the resolved bit and saved address
    // in packed slot order. As before these are Verilator observations.
    def packed(field: Completion => UInt): Seq[UInt] = {
      val more = neighbor.get.map(field)
      val extra = VecInit(more :+ 0.U(more.head.getWidth.W))
      val base = VecInit(bank.map(field))
      lanes.map(i => Mux(i.U < headAccepted, base(first + i.U), extra(guestOffset.get(i))))
    }
    val watchRamState = WireDefault(if (splice)
      Cat(state, Cat(packed(_.resolved.get.asUInt).reverse), 0.U(2.W))
      else Cat(state, bits(bank.map(_.resolved.get)), first))
    val watchRamAddr = WireDefault(if (splice) Cat(packed(_.result.data).reverse)
      else Cat(bank.map(_.result.data).reverse))
    dontTouch(watchRamState)
    dontTouch(watchRamAddr)
    Some((resolved, saved, names, value))
  } else None
  val twin = secondWinner.map { picks =>
    val beat = privateBeat(picks, true)
    val watchRamSecond = WireDefault(beat._5)
    dontTouch(watchRamSecond)
    assert(!(beat._1 & rapid.get._1).orR)
    assert(!(beat._3 & rapid.get._3).orR)
    beat
  }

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
    val (hit, store) = if (privateLoads) {
      // A matching address alone grants neither read permission nor a
      // side-effect-free access. Only EX2 may forward (with a successful
      // private beat). All other loads, including I/O, must use the port.
      (false.B, 0.U(32.W))
    } else if (drain) {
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
        ok && !fpWord(source.inst) && !fpWord(r.inst) &&
          source.data === r.data && source.inst(13, 12) >= r.inst(13, 12)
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
    if (btbEntries > 0 || stackOnly) {
      // EX2 reads the immutable prediction alongside the actual sum.
      // Validate the complete address with the result in WB. A wrong
      // target is a terminal even when the jump direction was correct.
      val saved = RegEnable(predictedRows.get(ex(i).row), exValid(i))
      val indirectHit = w.u.decoded.predicted && r.inst(6, 0) === RiscvOpcodes.JALR
      if (stackOnly) {
        entry.fromStack.get := indirectHit
      } else if (returnDepth > 0) {
        val usedStack = RegEnable(stackRows.get(ex(i).row), exValid(i))
        entry.fromStack.get := indirectHit && usedStack
        entry.indirectHit.get := indirectHit && !usedStack
      } else entry.indirectHit.get := indirectHit
      entry.miss := (w.u.decoded.predicted =/= r.taken) ||
        (indirectHit && Cat(saved, 0.U(2.W)) =/= r.target)
    } else entry.miss := w.u.decoded.predicted =/= r.taken
    if (steer) {
      // Terminate the new path at registers. No WB-to-PC chain through
      // a four-lane comparison and the rest of the fetch datapath.
      val correction = wbLive(i) && r.cause === Cause.none && entry.miss
      wbCorrection.get(i) := RegNext(correction, false.B)
      destinations.get(i) := RegNext(Mux(r.taken, r.target, r.pc + 4.U))
      if (checkpoint) {
        if (stagedCut) {
          // Form the mask in parallel with WB, before the one-hot
          // winning lane is known. Restore excludes the following edge.
          rawMiss.get(i) := wbValid(i) && r.cause === Cause.none && entry.miss
          rawBranch.get(i) := r.inst(6, 0) === RiscvOpcodes.BRANCH
          val limit = age(location(w, i))
          prefixRows.get(i) := RegNext(bits((0 until entries).map(k =>
            age(k.U(slotBits.W)) <= limit)))
        }
        conditional.get(i) := RegNext(r.inst(6, 0) === RiscvOpcodes.BRANCH)
        correctRows.get(i) := RegNext(w.row)
        correctStore.get(i) := RegNext(w.precedingStore)
        correctionTickets.foreach(_(i) := RegNext(w.priorStores.get))
      }
    }
    entry.foldedLink.foreach(_ := false.B)
    val primary = rapid.map(_._1(i)).getOrElse(false.B)
    val secondary = twin.map(_._1(i)).getOrElse(false.B)
    val resolved = primary || secondary
    entry.resolved.foreach(_ := resolved)
    entry.forwarded := hit && !resolved
    entry.value := Mux(hit, extract, r.data)
    rapid.foreach { case (_, data, _, _) =>
      when(resolved) {
        assert(r.load && r.cause === Cause.none && wbValid(i))
        entry.value := twin.map(port => Mux(secondary, port._2, data)).getOrElse(data)
      }
    }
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
      when(wbLive(i)) { terminal.get(i)(w.row) := (r.memory && !resolved) || fpWord(r.inst) || entry.miss || r.cause =/= Cause.none }
    }
    if (retimed) writeData.get(i) := entry.value
    else { when(write) { prf(w.u.dest) := entry.value } }
    woken(i) := bit(w.u.dest, if (drain) write && !r.load else write)
  }
  val loadNames = if (probeLoads) {
    // Offer at most one idle-port read one clock after WB. The selected load
    // has not reached the head snapshot yet. A refusal is simply discarded.
    // Retry the normal ordered request at the head in every case, including
    // an error. Only that request can fault or release a name.
    val candidates = lanes.map { i =>
      val r = results(i)
      wbLive(i) && r.load && r.rd =/= 0.U && r.cause === Cause.none &&
        r.data(31, 22) === "h200".U && (r.data(21, 0) <= "h3ffffc".U || !io.byteWindow)
    }
    val safe = lanes.map(i => candidates(i) &&
      atWb(i).priorStores.get === storesBefore.get._2)
    val chosen = PriorityEncoderOH(bits(safe))
    val staged = RegNext(chosen.orR, false.B)
    peekData.get := RegNext(Mux1H(chosen, results))
    val name = RegNext(Mux1H(chosen, atWb.map(_.u.dest)))
    val position = RegNext(Mux1H(chosen, lanes.map(i => slot(atWb(i).row, i))))
    val offer = staged && !cleanup && !halted
    preview.get := offer && permitPreview.get && !request.asUInt.orR
    val delivered = preview.get && io.mem.ready && !io.mem.error
    when(preview.get) {
      assert(!io.mem.valid && io.mem.mask === 0.U && peekData.get.load)
      assert(io.mem.addr(31, 22) === "h200".U && name =/= 0.U)
    }
    val watchLoad = WireDefault(Cat(bits(candidates), bits(safe), offer,
      delivered, position, accept.asUInt))
    dontTouch(watchLoad)
    retiringLoads.reduce(_ | _) | bit(name, delivered)
  } else 0.U(phys.W)
  if (drain) {
    val loads = if (probeLoads) loadNames else if (privateLoads)
      retiringLoads.reduce(_ | _) | rapid.get._3 else retiringLoads.reduce(_ | _)
    val loadValue = if (fusion) {
      val links = linkWrites.get
      assert(PopCount(links) <= 1.U && !(links.asUInt.orR && request.asUInt.orR))
      val local = bits(lanes.map(i => links(i) || (request(i) && bank(i).forwarded)))
      Mux(local.orR, Mux1H(local, bank.map(_.value)), readData)
    } else Mux(forwarded, Mux1H(request, bank.map(_.value)), readData)
    val enables = (woken.toSeq :+ RegNext(loads, 0.U(phys.W))) ++ twin.map(port => RegNext(port._3, 0.U(phys.W)))
    // On a denied/private miss neither write mask is live. An ordered
    // transfer and an accepted early read can never contend for this port.
    val returned = if (privateLoads) Mux(request.asUInt.orR, loadValue, rapid.get._4)
      else fp.map(port => Mux(port.valid, port.result, loadValue)).getOrElse(loadValue)
    val data = if (finishStores) {
      // Permission and the one-hot physical write mask are unchanged.
      // Select the matching saved private or ordered result in WB.
      val portData = Mux(RegNext(request.asUInt.orR), RegNext(loadValue), rapid.get._2)
      (results.map(_.data).toSeq :+ portData) ++ twin.map(_._2)
    } else (results.map(_.data).toSeq :+ RegNext(returned)) ++ twin.map(_._2)
    // Unresolved promises are canceled by cleanup. Check the exact mask
    // at WB, including simultaneous four-lane writes and back-to-back WAWs.
    if (checkpoint) {
      // A correction can cancel a promise in EX2 or at WB. Check the
      // entire original physical mask for every surviving writer.
      for (i <- lanes) {
        val due = RegNext(announce.get(i), 0.U(phys.W))
        val expected = RegNext(Mux(retain(location(ex(i), i)), due, 0.U), 0.U(phys.W))
        assert(woken(i) === Mux(retain(location(atWb(i), i)), expected, 0.U))
      }
    } else {
      val due = if (relay && !localProducts) {
        val stages = if (tagMatch) 2 else 3
        (1 to stages).foldLeft(announce.get.asUInt) { (mask, _) =>
          RegNext(Mux(cleanup, 0.U, mask), 0.U)
        }
      } else RegNext(announce.get.asUInt, 0.U)
      val expected = RegNext(Mux(cleanup, 0.U, due), 0.U)
      when(!cleanup) { assert(expected === woken.asUInt) }
    }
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
  val wake = laneWake.orElse(announce).getOrElse(woken).reduce(_ | _) |
    (if (probeLoads) loadNames else if (splitPermission) retiringLoads.reduce(_ | _) | lateClear.get
    else if (privateLoads) retiringLoads.reduce(_ | _) | rapid.get._3 | twin.map(_._3).getOrElse(0.U)
    else retiringLoads.reduce(_ | _))
  busy := Mux(fullFlush, 0.U, (busy & ~wake) | allocated)
  when(push) { tail := tail + 1.U }
  when(pop) { head := afterPop }
  when(push =/= pop) { count := Mux(push, count + 1.U, count - 1.U) }
  if (splice) when(popTwo) { count := count - Mux(push, 1.U, 2.U) }
  when(fullFlush) {
    head := 0.U
    tail := 0.U
    count := 0.U
    lastStore := 0.U
  }

  if (checkpoint) {
    // One post-rename map per row. Undo only writers *after* the cut
    // in descending lane order. For a repeated rd the earliest killed
    // writer holds the physical name that should survive.
    val maps = Mem(rows, Vec(32, UInt(tagBits.W)))
    val undo = Mem(rows, Vec(width - 1, UInt((5 + tagBits).W)))
    val names = Reg(Vec(rows, lanesOf(UInt(tagBits.W))))
    when(push) {
      maps(tail) := speculative
      undo(tail) := VecInit(lanes.tail.map { i =>
        val u = dispatch(i)
        Cat(Mux(dispatchMask(i) && u.decoded.op.writes, u.decoded.op.dec.rd, 0.U), u.old)
      })
      names(tail) := VecInit(dispatch.map(_.dest))
    }
    val row = cut(slotBits-1, log2Ceil(width))
    val lane = cut(log2Ceil(width)-1, 0)
    val recoverMap = RegEnable(maps(row), repair)
    val recoverUndo = RegEnable(undo(row), repair)
    val recoverLane = RegEnable(lane, repair)
    for (i <- lanes) {
      sampleKeep.get(i) := keep(i)(sampleRow)
      val replace = Mux(push, UIntToOH(tail, rows), 0.U)
      val mark = Mux(repair && lane === i.U, UIntToOH(row, rows), 0.U)
      repaired.get(i) := (repaired.get(i) & keep(i) & ~replace) | mark
    }
    when(repair) {
      assert(!push && !issue.asUInt.orR && (row - head) < count)
      assert(live(lane)(row) && complete(lane)(row) && !pending(lane)(row))
      assert(!accept(lane) || row =/= head)
      tail := row + 1.U
      val remaining = ((row - head) +& 1.U) - pop.asUInt
      count := (if (splice) remaining - popTwo.asUInt else remaining)
      lastStore := storeAtCut.get
    }
    // On the next edge the killed suffix and retiring older prefix
    // have left live. Fold the survivors into current committed ownership.
    // A free-list snapshot from dispatch would lose intervening releases.
    val writes = if (stagedCut) {
      val flags = Reg(Vec(rows, UInt(width.W)))
      when(push) { flags(tail) := bits(dispatch.map(_.dest =/= 0.U)) }
      Some(flags)
    } else None
    val writers = for (r <- rowsRange; i <- lanes) yield
      live(i)(r) && writes.map(_(r)(i)).getOrElse(names(r)(i) =/= 0.U)
    restoreCount.get := PopCount(writers)
    events.surviving.get := restoreCount.get
    restoreNames.get := (for (r <- rowsRange; i <- lanes) yield
      bit(names(r)(i), live(i)(r) && names(r)(i) =/= 0.U)).reduce(_ | _)
    when(restore) {
      assert(!push && !allocated.orR && !fMask.orR && !dMask.orR && !renameMask.orR)
      assert((used & restoreNames.get) === 0.U && PopCount(restoreNames.get) === restoreCount.get)
      speculative := recoverMap
      for (i <- lanes.tail.reverse) {
        val entry = recoverUndo(i-1)
        val rd = entry(tagBits+4, tagBits)
        when(i.U > recoverLane && rd =/= 0.U) { speculative(rd) := entry(tagBits-1, 0) }
      }
      free := ~(used | restoreNames.get)
      busy := busy & ~wake & restoreNames.get
    }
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

  if (blockStudy) {
    // These combinational taps are read by Verilator. No extra top
    // ports, observer registers or counter reductions in the mapped DUT.
    val watchFront = WireDefault(Cat(retried, following, !parked && advance && !flush,
      Mux(advance && !flush, fMask & fetchMask.asUInt, 0.U(width.W))))
    val watchPush = WireDefault(Cat(push, tail, bits(lanes.map(i =>
      dispatchMask(i) && dispatch(i).decoded.predicted)), bits(lanes.map { i =>
      val c = dispatch(i).decoded.op.c
      dispatchMask(i) && (c.jump || c.branch)
    }), dispatchMask))
    val watchWrite = WireDefault(Cat(wbValid.asUInt, Cat(atWb.map(_.row).reverse)))
    val watchReady = WireDefault(Cat(ready.reverse))
    val watchPop = WireDefault(Cat(cleanup, pop, head))
    dontTouch(watchFront)
    dontTouch(watchPush)
    dontTouch(watchWrite)
    dontTouch(watchReady)
    dontTouch(watchPop)
  }
  assert(count <= rows.U)
  assert(!free(0) && !busy(0) && prf(0) === 0.U)
  assert((used & free) === 0.U && PopCount(used) === 32.U)
  if (probeLoads) {
    // The busy clear is idempotent. Only a successful earlier preview of
    // this still-live destination can explain an already-clear ordered read.
    // Track ownership in the assertion layer, outside the synthesized core.
    chisel3.layer.block(chisel3.layers.Verification.Assert) {
      val observed = RegInit(0.U(phys.W))
      // Observe existing interface, advance and ALU wake masks. This
      // leaves the production netlist independent of verification fanout.
      val byLoad = lanes.foldLeft(wake)((m, i) => m & ~announce.get(i))
      val atHead = Mux(preview.get, 0.U, byLoad)
      val newPreview = Mux(preview.get, byLoad, 0.U)
      val confirmed = observed & atHead
      assert((wake & ~busy) === confirmed)
      assert((observed & (newPreview | allocated | free | used)) === 0.U)
      when(cleanup) { assert(!allocated.orR && !newPreview.orR) }
      observed := Mux(cleanup, 0.U, (observed & ~atHead) | newPreview)
    }
  } else assert((wake & ~busy) === 0.U)
  assert(!halted || (count === 0.U && !io.mem.valid && !accept.asUInt.orR))
}

object GenerateSpecu extends App {
  require(args.isEmpty || args.toList == List("zmmul"))
  val out = if (args.nonEmpty) "generated/zmmul/specu" else "generated"
  _root_.circt.stage.ChiselStage.emitSystemVerilogFile(
    new RiscvSpeculative(Window(zmmul = args.nonEmpty)), args = Array("--target-dir", out),
    firtoolOpts = Array("--disable-all-randomization", "--strip-debug-info",
      "--lowering-options=disallowLocalVariables,disallowPackedArrays"))
}
