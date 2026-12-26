// Licensed under the Solderpad Hardware License v 2.1
package scabook.riscv

import chisel3._
import chisel3.util._

// One instance per line-interleaved bank. Each physical core has private
// arrays. A thread does not acquire a second private cache or LLC quota.
case class TerracePlan(cores: Int = 1, banks: Int = 8, line: Int = 64,
                       iBytes: Int = 65536, iWays: Int = 4,
                       dBytes: Int = 98304, dWays: Int = 6,
                       l2Bytes: Int = 2 << 20, l2Ways: Int = 8,
                       sharedBytes: Int = 0, sharedWays: Int = 8,
                       missSlots: Int = 3, readPorts: Int = 2) {
  require(cores == 1 || cores == 2)
  require(Set(32,64,128)(line) && banks >= 2 && isPow2(banks))
  require(missSlots >= 1 && missSlots <= 16 && Set(1,2)(readPorts))
  val shared = if(sharedBytes == 0) cores*(2 << 20) else sharedBytes
  val shift = log2Ceil(line*banks)
  val keyBits = 28-shift
  def sets(bytes: Int, ways: Int): Int = {
    val count = bytes / (ways*line*banks)
    require(ways >= 2 && count >= 2 && isPow2(count) && count*ways*line*banks == bytes)
    count
  }
  val si = sets(iBytes,iWays)
  val sd = sets(dBytes,dWays)
  val s2 = sets(l2Bytes,l2Ways)
  val sl = sets(shared,sharedWays)
  val scrub = Seq(si,sd,s2,sl).max
}

// The tag is the complete RAM line key within this slice. Tags and data are
// separate memories. Cold initialization scrubs metadata only. No assumed
// power-on value of uninitialized payload memories.
class TerraceLine(p: TerracePlan) extends Bundle {
  val key = UInt(p.keyBits.W)
  val dirty = Bool()
  val bits = UInt((8*p.line).W)
}
class TerraceArray(p: TerracePlan, sets: Int, ways: Int, clear: Bool, index: UInt,
                   random: Bool, entropy: UInt, instruction: Boolean = false) {
  val sb = log2Ceil(sets)
  val wb = log2Ceil(ways)
  val tags = Mem(sets,Vec(ways,UInt(p.keyBits.W)))
  val data = Mem(sets*ways,new TerraceLine(p))
  val rr = Mem(sets,UInt(wb.W))
  val mask = Mem(sets,UInt(ways.W))
  // Only the small I array needs instant invalidation at FENCE.I.
  val live = if(instruction) Some(RegInit(0.U(sets.W))) else None
  def offset(key: UInt): UInt = key(sb-1,0)
  def pos(s: UInt, way: UInt): UInt = (s * ways.U + way)(log2Ceil(sets*ways)-1,0)
  def presence(s: UInt): UInt = Mux(live.map(_(s)).getOrElse(true.B),mask(s),0.U)
  class Lookup(key: UInt) {
    val s = offset(key)
    val active = presence(s)
    val row = tags(s)
    val matching = VecInit(row.map(_ === key)).asUInt & active
    val hit = matching.orR && !clear
    val way = OHToUInt(matching)
    val addr = pos(s,way)
    val value = data(addr)
  }
  def read(key: UInt) = new Lookup(key)
  // One mutation per slice array per cycle. A fill has priority over a
  // demand write. Invalidation on migration removes only the promoted way.
  val fill = WireDefault(false.B)
  val drop = WireDefault(false.B)
  val update = WireDefault(false.B)
  val flush = WireDefault(false.B)
  val incoming = WireDefault(0.U.asTypeOf(new TerraceLine(p)))
  val slot = read(incoming.key)
  val r = entropy(wb-1,0)
  val choose = Mux(random,Mux(r >= ways.U,r-ways.U,r),rr(slot.s))(wb-1,0)
  val way = Mux(slot.hit,slot.way,Mux(slot.active.andR,choose,PriorityEncoder(~slot.active)))
  val victim = data(pos(slot.s,way))
  val displaced = fill && !slot.hit && slot.active.andR
  val valid = slot.active | UIntToOH(way,ways)
  when(clear) {
    mask(index(sb-1,0)) := 0.U
    rr(index(sb-1,0)) := 0.U
  }.elsewhen(fill || update) {
    assert(!(update && !slot.hit))
    data(pos(slot.s,way)) := incoming
    val next = WireDefault(slot.row)
    next(way) := incoming.key
    tags(slot.s) := next
    mask(slot.s) := valid
    when(fill && !slot.hit) { rr(slot.s) := Mux(way === (ways-1).U,0.U,way+1.U) }
    live.foreach(x => x := x | UIntToOH(slot.s,sets))
  }.elsewhen(drop && slot.hit) {
    mask(slot.s) := slot.active & ~slot.matching
  }
  live.foreach(x => when(flush) { x := 0.U })
}

class TerraceSlice(val p: TerracePlan, metered: Boolean = false) extends Module {
  // Observational ports only. Provide exact fill/victim identity for
  // attribution independently of tag hits on a replayed demand.
  val changeD = if(metered) Some(IO(Output(new Bundle {
    val fill = Bool()
    val arriving = UInt(p.keyBits.W)
    val replaced = Bool()
    val leaving = UInt(p.keyBits.W)
    val dirty = Bool()
  }))) else None
  private val kb = p.keyBits
  private val lb = p.line*8
  class Request extends Bundle {
    val core = Bool()
    val inst = Bool()
    val key = UInt(kb.W)
  }
  val io = IO(new Bundle {
    val resetDone = Output(Bool())
    val idle = Output(Bool())
    val random = Input(Bool())
    val lat2 = Input(UInt(12.W))
    val lat3 = Input(UInt(12.W))
    val latRam = Input(UInt(12.W))
    val depth = Input(UInt(5.W))
    val core = Input(Bool())
    val fence = Input(UInt(p.cores.W))
    val i = Flipped(Valid(UInt(kb.W)))
    val iHit = Output(Bool())
    val iLine = Output(UInt(lb.W))
    val d = Flipped(Valid(UInt(kb.W)))
    val dHit = Output(Bool())
    val dLine = Output(UInt(lb.W))
    val other = Flipped(Valid(UInt(kb.W)))
    val second = Output(Bool())
    val value = Output(UInt(lb.W))
    val change = Input(Bool())
    val merged = Input(UInt(lb.W))
    val outstanding = Output(UInt(5.W))
    val allocate = Output(Bool())
    val joined = Output(Bool())
    val full = Output(Bool())
    val fill = Output(Bool())
    val owner = Output(Bool())
    val source = Output(UInt(3.W))
    val victim = Output(UInt(3.W))
    val write = Output(Bool())
    val transfer = Output(UInt(kb.W))
    val toRam = Output(UInt(lb.W))
    val fromRam = Input(UInt(lb.W))
    val busReady = Input(Bool())
    val read = Output(Bool())
  })
  val cursor = RegInit(0.U((log2Ceil(p.scrub)+1).W))
  val clearing = cursor < p.scrub.U
  when(clearing) { cursor := cursor + 1.U }
  io.resetDone := !clearing
  val rng = RegInit(1.U(16.W))
  def way(sets: Int, count: Int, ro: Boolean=false) =
    new TerraceArray(p,sets,count,clearing,cursor,io.random,rng,ro)
  val ins = Seq.fill(p.cores)(way(p.si,p.iWays,true))
  val dat = Seq.fill(p.cores)(way(p.sd,p.dWays))
  changeD.foreach { m =>
    require(p.cores==1)
    m.fill := dat.head.fill
    m.arriving := dat.head.incoming.key
    m.replaced := dat.head.displaced
    m.leaving := dat.head.victim.key
    m.dirty := dat.head.victim.dirty
  }
  val mid = Seq.fill(p.cores)(way(p.s2,p.l2Ways))
  val last = way(p.sl,p.sharedWays)
  def select[T <: Data](xs: Seq[T], c: Bool): T =
    if (p.cores == 1) xs.head else Mux(c,xs(1),xs.head)
  val ih = ins.map(_.read(io.i.bits))
  val dh = dat.map(_.read(io.d.bits))
  val extra = dat.map(_.read(io.other.bits))
  io.iLine := select(ih.map(_.value.bits),io.core)
  io.dLine := select(dh.map(_.value.bits),io.core)
  io.value := select(extra.map(_.value.bits),io.core)
  val entries = Reg(Vec(p.missSlots,new Request))
  val busy = RegInit(0.U(p.missSlots.W))
  val head = RegInit(0.U(log2Ceil(p.missSlots).max(1).W))
  val tail = RegInit(0.U(log2Ceil(p.missSlots).max(1).W))
  val task = if (p.missSlots==1) entries(0) else entries(head)
  val inspect :: pending :: carry2 :: carry3 :: drain :: Nil = Enum(5)
  val state = RegInit(inspect)
  val delay = RegInit(0.U(12.W))
  val spill = Reg(new TerraceLine(p))
  val home = Reg(Bool())
  val have = busy.orR
  io.idle := !have && state === inspect && !clearing
  io.outstanding := PopCount(busy)
  val permit = !clearing && (state =/= pending || delay.orR)
  // Reads may hit during an outstanding refill. The installation edge
  // owns the arrays: this avoids ambiguous read-during-write semantics.
  val installing = state === pending && !delay.orR
  io.iHit := io.i.valid && permit && select(ih.map(_.hit),io.core)
  io.dHit := io.d.valid && permit && select(dh.map(_.hit),io.core)
  io.second := (p.readPorts==2).B && io.other.valid && permit && select(extra.map(_.hit),io.core)
  val firstMiss = io.d.valid && !io.dHit
  val fetchMiss = io.i.valid && !io.iHit
  val key = Mux(firstMiss,io.d.bits,io.i.bits)
  val request = (firstMiss || fetchMiss) && !installing && !clearing
  val duplicate = (VecInit(entries.map(r => r.key===key && r.core===io.core &&
    r.inst=== !firstMiss)).asUInt & busy).orR
  val limit = busy.andR || io.outstanding >= io.depth
  io.joined := request && duplicate
  io.full := request && !duplicate && limit
  io.allocate := request && !duplicate && !limit
  when(io.allocate) {
    val w = if(p.missSlots==1) entries(0) else entries(tail)
    w.key := key
    w.core := io.core
    w.inst := !firstMiss
    tail := Ring.add(tail,1.U,p.missSlots.max(2))
  }
  // A store changes bytes only upon the processor's final accept.
  for(c <- dat.indices) {
    ins(c).flush := io.fence(c)
    when(io.change && io.core===c.U) {
      assert(io.dHit)
      dat(c).update := true.B
      dat(c).incoming.key := io.d.bits
      dat(c).incoming.dirty := true.B
      dat(c).incoming.bits := io.merged
    }
  }
  val a = dat.map(_.read(task.key))
  val b = mid.map(_.read(task.key))
  val l = last.read(task.key)
  val hits = a.map(_.hit) ++ b.map(_.hit) ++ Seq(l.hit)
  val hit = hits.reduce(_ || _)
  val peer = if(p.cores==1) false.B else Mux(task.core,a(0).hit||b(0).hit,a(1).hit||b(1).hit)
  val inD = a.map(_.hit).reduce(_ || _)
  val in2 = b.map(_.hit).reduce(_ || _)
  val atHome = select(a.map(_.hit),task.core)
  val current = Mux1H(hits,a.map(_.value) ++ b.map(_.value) ++ Seq(l.value))
  val incoming = Wire(new TerraceLine(p))
  incoming.key := task.key
  incoming.bits := Mux(hit,current.bits,io.fromRam)
  incoming.dirty := hit && current.dirty
  val latency = Mux(inD || in2,io.lat2,Mux(l.hit,io.lat3,io.latRam))
  val install = installing && (hit || io.busReady)
  io.fill := install
  io.read := installing && !hit
  io.write := state === drain
  io.transfer := Mux(io.write,spill.key,task.key)
  io.toRam := spill.bits
  io.owner := task.inst
  io.source := Mux(peer,4.U,Mux(inD,1.U,Mux(in2,2.U,Mux(l.hit,3.U,0.U))))
  io.victim := 0.U
  def take(v: TerraceArray, next: UInt): Unit = {
    when(v.displaced) { spill := v.victim; state := next }
  }
  def drop(v: TerraceArray): Unit = {
    v.drop := true.B
    v.incoming.key := task.key
  }
  // The sole writable copy moves between D, private victim L2 and shared
  // L3. Instruction copies are clean. A peer read snoops the current owner.
  when(state === inspect && have) {
    delay := Mux(latency > 2.U,latency-2.U,0.U)
    state := pending
  }
  when(state === pending && delay.orR) { delay := delay - 1.U }
  when(install) {
    assert(PopCount(hits) <= 1.U)
    home := task.core
    state := inspect
    head := Ring.add(head,1.U,p.missSlots.max(2))
    rng := Cat(rng(14,0),rng(15)^rng(13)^rng(12)^rng(10))
    for(c <- dat.indices) {
      when(task.inst && task.core===c.U) {
        ins(c).incoming := incoming
        ins(c).incoming.dirty := false.B
        ins(c).fill := true.B
        // Keep the unified copy. A remote read need not migrate it.
        when(!inD && !in2) {
          mid(c).incoming := incoming
          mid(c).fill := true.B
          take(mid(c),carry3)
          when(l.hit) { drop(last) }
        }
      }
      when(!task.inst && !atHome) {
        when(task.core===c.U) {
          dat(c).fill := true.B
          dat(c).incoming := incoming
          take(dat(c),carry2)
        }.elsewhen(a(c).hit) { drop(dat(c)) }
        when(b(c).hit) { drop(mid(c)) }
        when(l.hit) { drop(last) }
      }
    }
  }
  when(state === carry2) {
    state := inspect
    io.victim := Mux(spill.dirty,1.U,0.U)
    for(c <- mid.indices) {
      when(home===c.U) {
        mid(c).fill := true.B
        mid(c).incoming := spill
        take(mid(c),carry3)
      }
    }
  }
  when(state === carry3) {
    state := inspect
    io.victim := Mux(spill.dirty,2.U,0.U)
    last.fill := true.B
    last.incoming := spill
    when(last.displaced && last.victim.dirty) { spill := last.victim; state := drain }
  }
  when(io.write && io.busReady) { state := inspect; io.victim := 3.U }
  def bit(x: UInt): UInt = if(p.missSlots==1) 1.U else UIntToOH(x,p.missSlots)
  busy := (busy | Mux(io.allocate,bit(tail),0.U)) & ~Mux(install,bit(head),0.U)
  when(!clearing) {
    assert(!io.core || (p.cores==2).B)
    assert(io.depth =/= 0.U)
    assert(!(io.read && io.write))
  }
}
