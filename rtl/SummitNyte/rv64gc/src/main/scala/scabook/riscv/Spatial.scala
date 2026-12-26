// Licensed under the Solderpad Hardware License v 2.1
package scabook.riscv

import chisel3._
import chisel3.util._

// One shared sector hierarchy and backing crossbar. The integer window is
// split into spatial slices, with fixed issue reservations and independent
// recovery. Each bank can serve either context, with alternating preference.
class Spatial(p: Summit, measured: Boolean = false) extends Module {
  val width = p.width.dispatch
  val n = p.threads
  val w = width / n
  val b = p.l1d.banks
  val io = IO(new Bundle {
    val meter = if(measured) Some(Output(Vec(width,UInt(53.W)))) else None
    val erased = if(measured) Some(Output(Vec(b,UInt(17.W)))) else None
    val enable = Input(UInt(n.W))
    val deviceWord = if (p.packing.nonEmpty) Some(Input(UInt(61.W))) else None
    val resetPc = Input(Vec(n,UInt(64.W)))
    val time = Input(UInt(64.W))
    val pending = Input(Vec(n,UInt(12.W)))
    val fetch = Vec(n,new FetchBlock(16))
    val icFill = Output(UInt(n.W))
    val icSplit = Output(UInt(n.W))
    val precise = new MemoryPort
    val ram = Vec(b,new MemoryPort)
    val owner = Output(UInt(1.W))
    val commits = Output(Vec(width,new Retirement))
    val writes = Output(Vec(width,new Probe))
    val trap = Output(Vec(n,new Trap))
    val internal = Output(Vec(n,new WindowStats(w,p.packing.nonEmpty)))
    val bank = Output(Vec(b,new BankCounters))
    val conflict = Output(UInt(b.W))
    val idle = Output(Bool())
  })
  val systems = Seq.fill(n)(Module(new SummitHart(p,w,width)))
  val controls = systems.map(_.io)
  require(p.packing.forall(_.shared))
  val engines = Seq.fill(n) {
    if (p.packing.nonEmpty) Module(new PackedWindow(p,measured)).io else Module(new Window(p)).io
  }
  val banks = Seq.fill(b)(Module(new DataBank(p,measured)).io)
  val prefer = RegInit(false.B)
  val idle = banks.map(_.idle).reduce(_ && _)
  io.idle := idle
  val requests = engines.flatMap(_.preview)
  val ports = engines.flatMap(_.data)
  val slow = controls.map(_.mem)
  val some = slow.map(_.valid).reduce(_ || _)
  // A later arrival cannot steal a stalled precise request.
  val locked = RegInit(false.B)
  val saved = RegInit(false.B)
  val candidate = if(n==1) false.B else slow(1).valid && (!slow.head.valid || prefer)
  val owner = Mux(locked,saved,candidate)
  val port = io.precise
  when(port.valid && !port.ready) {
    locked := true.B
    saved := owner
  }.otherwise { locked := false.B }
  when(locked) { assert(port.valid && owner === saved) }
  io.owner := owner
  port.valid := some && idle
  port.address := Mux(owner,slow.last.address,slow.head.address)
  port.data := Mux(owner,slow.last.data,slow.head.data)
  port.write := port.valid && Mux(owner,slow.last.write,slow.head.write)
  port.size := Mux(owner,slow.last.size,slow.head.size)
  val write = port.valid && port.ready && !port.error && port.write
  when(port.ready && port.valid) { prefer := !owner }
  val accepted = ports.map(x => x.valid && x.ready)
  val bankBits = log2Ceil(b)
  def bank(a: UInt) = a(bankBits+2,3)
  val route = Wire(Vec(b,UInt(width.W)))
  val second = Wire(Vec(b,UInt(width.W)))
  val conflict = Wire(Vec(b,Bool()))
  for (k <- banks.indices) {
    val a = banks(k)
    val pick = RegInit(false.B)
    val choices = VecInit(requests.map(r => r.valid && bank(r.addr) === k.U)).asUInt
    val choice = if(n==1) PriorityEncoderOH(choices) else {
      val lo = choices(w-1,0)
      val hi = choices(width-1,w)
      Mux((pick && hi.orR) || !lo.orR,Cat(PriorityEncoderOH(hi),0.U(w.W)),
          Cat(0.U(w.W),PriorityEncoderOH(lo)))
    }
    conflict(k) := PopCount(choices) > 1.U && !some
    route(k) := Mux(some,0.U,choice)
    a.probe := Mux1H(choice.asBools,requests)
    a.probe.valid := route(k).orR
    a.accept := (VecInit(accepted).asUInt & route(k)).orR
    // Only the oldest primary request can allocate a miss. A rejected
    // secondary can become primary as the ordinary arbiter rotates.
    second(k) := 0.U
    a.extra.foreach { x =>
      val reads = VecInit(requests.map(r => !r.store)).asUInt
      val others = choices & reads & ~choice
      val grant = Mux(!some && !a.probe.store,PriorityEncoderOH(others),0.U)
      second(k) := grant
      x.probe := Mux1H(grant.asBools,requests)
      x.probe.valid := grant.orR
      x.accepted := (VecInit(accepted).asUInt & grant).orR
      assert(!(grant & route(k)).orR)
    }
    a.invalidate.valid := write && bank(port.address) === k.U && port.address(63,28) === 8.U
    a.invalidate.bits := port.address(63,3)
    if (n==2) {
      // Priority rotates on a completed transfer, or after a stalled
      // claimant, so misses cannot block a hit from the other thread.
      when(loAndHi(choices)) { pick := !pick }
    }
    io.erased.foreach { v =>
      val tag = a.observe.get
      v(k) := Cat(tag.invalid,tag.l1,tag.l2)
    }
    io.ram(k) <> a.ram
    io.bank(k) := a.stats
  }
  def loAndHi(bits: UInt): Bool = bits(w-1,0).orR && bits(width-1,w).orR
  io.conflict := conflict.asUInt
  for (j <- ports.indices) {
    val responses = banks.indices.flatMap { k =>
      val a = banks(k)
      Seq((route(k)(j),a.ready,a.data)) ++
        a.extra.toSeq.map(x => (second(k)(j),x.ready,x.data))
    }
    io.meter.foreach { v =>
      val m = banks.indices.map { k =>
        val tag = banks(k).observe.get
        val valid = (route(k)(j) || second(k)(j)) && tag.active
        val hit = Mux(route(k)(j),tag.primary,tag.secondary)
        (valid,valid && hit)
      }
      v(j) := Cat(m.map(_._1).reduce(_ || _),m.map(_._2).reduce(_ || _),
        accepted(j),engines(j/w).demand.get(j%w))
    }
    ports(j).ready := responses.map { case (grant,ready,_) => grant && ready }.reduce(_ || _)
    ports(j).read := Mux1H(responses.map(_._1),responses.map(_._3))
    ports(j).error := false.B
    io.writes(j) := requests(j)
    io.writes(j).valid := accepted(j) && ports(j).write
    when(accepted(j)) {
      assert(requests(j).valid && requests(j).addr === ports(j).address)
      assert(requests(j).store === ports(j).write)
    }
  }
  // One private I-cache quota per context. A second predicted block may
  // reuse bytes already returned, without inventing a second miss port.
  val scan = if(p.packing.exists(_.second)) 2*w else w
  val supply = Seq.fill(n)(Module(new FetchCache(p.l1i,n,scan)).io)
  io.icFill := VecInit(supply.map(_.refill)).asUInt
  io.icSplit := VecInit(supply.map(_.split)).asUInt
  for (t <- controls.indices) {
    val c = controls(t)
    val e = engines(t)
    val f = supply(t).request
    io.fetch(t) <> supply(t).block
    supply(t).invalidate := c.retire.valid && c.retire.insn(14,0) === "h100f".U
    c.hart := t.U
    c.resetPc := io.resetPc(t)
    c.time := io.time
    c.pending := io.pending(t)
    c.snoop.valid := RegNext(write && owner =/= t.U,false.B)
    c.snoop.bits := RegNext(port.address)
    for (j <- ports.indices) {
      val snoop = systems(t).invalidate.get(j)
      snoop.valid := RegNext(accepted(j) && ports(j).write && (j/w!=t).B,false.B)
      snoop.bits := RegNext(ports(j).address)
    }
    c.mem.ready := port.ready && idle && owner === t.U && some
    c.mem.error := port.error
    c.mem.read := port.read
    e.h <> systems(t).window.get
    e.enable := io.enable(t)
    e.deviceWord.foreach(_ := io.deviceWord.get)
    io.trap(t) := c.trap
    io.internal(t) := e.stats
    for (j <- 0 until w) {
      io.commits(t*w+j) := (if(j==0) Mux(c.retire.valid,c.retire,e.h.commit(j)) else e.h.commit(j))
    }
    // A fence and a precise fetch wait for the store buffers. Ordinary
    // speculative fetches do not observe an unretired instruction store.
    val draining = banks.map(_.stats.buffer).reduce(_ || _)
    f.valid := e.fetch.valid || (c.fetch.valid && !draining)
    f.address := Mux(e.fetch.valid,e.fetch.address,c.fetch.address)
    c.fetch.read := f.bits(31,0) & Mux(c.fetch.size===1.U,"hffff".U,"hffffffff".U)
    c.fetch.error := c.fetch.address(63,28) =/= 8.U && c.fetch.address(63,6) =/= 64.U
    c.fetch.ready := f.ready && !draining
    e.extra.foreach { second =>
      val offset = second.address - e.fetch.address
      second.ready := e.fetch.valid && f.ready && offset <= (w*4).U
      second.bits := (f.bits >> (offset(log2Ceil(w*4),0)<<3))(32*w-1,0)
    }
    e.fetch.bits := f.bits(32*w-1,0)
    e.fetch.ready := f.ready
    assert(!c.fetch.valid || !e.fetch.valid)
    assert(!c.retire.valid || !e.h.commit.map(_.valid).reduce(_ || _))
  }
}
