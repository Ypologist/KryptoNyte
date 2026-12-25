// Licensed under the Solderpad Hardware License v 2.1
package scabook.riscv

import chisel3._
import chisel3.util._

class ThreadIO(n: Int) extends Bundle {
  // Static membership. A host may park a finished context after its
  // final acknowledged store. Re-entry starts a new program at reset.
  val active = Input(UInt(n.W))
  val fetchHart = Output(UInt(2.W))
  val commitHart = Output(UInt(2.W)) // also the data port's address space
  val stopped = Output(UInt(n.W))
  val traps = Output(Vec(n, new Trap))
  val issue = Output(Vec(n, UInt(4.W)))
  val issuePc = Output(Vec(4, UInt(32.W)))
  val denied = Output(Vec(n, UInt(4.W)))
  val fetchWait = Output(UInt(n.W))
  val commitWait = Output(UInt(n.W))
  val redirect = Output(UInt(n.W))
  val full = Output(UInt(n.W))
  val forwarded = Output(Bool())
}

/** Exactly one of these pipelines per bank, independent of the hart count.
  * Operands are selected in RR. The context carries the corresponding
  * scheduled operation and local squash bits alongside EX1 and EX2.
  */
class SimulLane(zmmul: Boolean = false) extends Module {
  val in = IO(Input(new Operands))
  val byteWindow = IO(Input(Bool()))
  val result = IO(Output(new Result))
  val x = RegNext(in)
  val partial = RegNext(SlicedExecute.start(x.op, x.a, x.b))
  val value = SlicedExecute.finish(partial, byteWindow)
  if (zmmul) {
    // The winning context supplies both operands. No product hardware in the contexts.
    val product = ScalarProduct.split(x.op.inst, x.a, x.b, true.B)
    when(ScalarProduct.accepts(partial.op.inst)) { value.data := product }
  }
  result := value
}

/** SimulNyte. One four-word fetch port, four shared issue / execution
  * lanes and one four-slot retirement port. D7 supplies partitioned
  * windows. Only the head of the selected context may touch memory.
  */
class RiscvSimul(val n: Int, solo: Boolean = false, zmmul: Boolean = false) extends Module {
  require(Set(1, 2, 4)(n))
  val io = IO(new CoreIO(4))
  val threads = IO(new ThreadIO(n))
  val cfg = Window(width = 4, entries = 32, deep = true, retimed = true, drain = true,
    solo = solo, zmmul = zmmul, extraRegisters = if (solo) 16 else 0)
  if (solo) {
    val previous = RegNext(threads.active, Fill(n, true.B))
    assert((threads.active & ~previous) === 0.U)
  }
  private val harts = 0 until n
  val contexts = harts.map(h => withReset(reset.asBool || !threads.active(h)) {
    Module(new RiscvSpeculative(cfg, shared = true))
  })
  private val ports = contexts.map(_.link.get)

  def mask(f: Int => Bool): UInt = VecInit(harts.map(f)).asUInt
  def index(one: UInt): UInt = if (n == 1) 0.U else OHToUInt(one)

  // A rotating starting point per resource. Step after service, not
  // every clock: a periodic contender cannot monopolize the grant.
  def arbitrate(want: UInt, start: Int, hold: Bool = false.B): UInt = {
    val requests = want & threads.active
    val next = RegInit(((1 << n) - 1 << (start % n) & ((1 << n) - 1)).U(n.W))
    val upper = requests & next
    val choice = Mux(upper.orR, PriorityEncoderOH(upper), PriorityEncoderOH(requests))
    val selected = if (n == 1) requests else {
      // A blocked transaction is non-preemptible, even when another
      // request appears with higher priority during the wait.
      val locked = RegInit(0.U(n.W))
      val winner = Mux(locked.orR, locked, choice)
      locked := Mux(hold, winner, 0.U)
      winner
    }
    when(selected.orR && !hold) {
      next := Mux(selected(n-1), Fill(n, true.B), ~(selected | (selected - 1.U)))
    }
    assert(PopCount(selected) <= 1.U && (selected & ~requests) === 0.U)
    selected
  }

  val fetchRequests = mask(h => ports(h).fetchRequest)
  val fetch = arbitrate(fetchRequests, 0)
  val commitRequests = mask(h => ports(h).commitRequest)
  val commit = arbitrate(commitRequests, 0, io.mem.valid && !io.mem.ready)
  threads.fetchHart := index(fetch)
  threads.commitHart := index(commit)
  threads.fetchWait := fetchRequests & threads.active & ~fetch
  threads.commitWait := commitRequests & threads.active & ~commit
  threads.stopped := mask(h => contexts(h).io.halted) & threads.active
  threads.redirect := mask(h => contexts(h).events.redirect) & threads.active
  threads.full := mask(h => contexts(h).events.blockedRob) & threads.active
  threads.forwarded := (mask(h => contexts(h).events.forwarded) & commit).orR
  io.fetchPc := Mux1H(fetch, contexts.map(_.io.fetchPc))
  io.mem.valid := (commit & mask(h => contexts(h).io.mem.valid)).orR
  io.mem.addr := Mux1H(commit, contexts.map(_.io.mem.addr))
  io.mem.mask := Mux1H(commit, contexts.map(_.io.mem.mask))
  io.mem.wdata := Mux1H(commit, contexts.map(_.io.mem.wdata))
  io.retire := Mux1H(commit, contexts.map(_.io.retire))
  io.block := Mux1H(commit, contexts.map(_.io.block))
  io.halted := threads.active.orR && threads.stopped === threads.active
  io.trap := Mux1H(PriorityEncoderOH(threads.stopped), contexts.map(_.io.trap))

  for (h <- harts) {
    val core = contexts(h).io
    core.fetch := io.fetch
    core.byteWindow := io.byteWindow
    core.mem.ready := commit(h) && io.mem.ready
    core.mem.error := commit(h) && io.mem.error
    core.mem.rdata := Mux(commit(h), io.mem.rdata, 0.U)
    ports(h).fetchGrant := fetch(h)
    ports(h).commitGrant := commit(h)
    ports(h).exclusive.foreach(_ := threads.active === (1 << h).U)
    threads.traps(h) := core.trap
    threads.issue(h) := contexts(h).events.issueMask
    threads.denied(h) := ports(h).ready.asUInt & ~threads.issue(h) & Fill(4, threads.active(h))
    when(!commit(h)) {
      assert(!core.retire.map(_.valid).reduce(_ || _) && !core.mem.valid)
    }
  }
  for (i <- 0 until 4) {
    val grant = arbitrate(mask(h => ports(h).ready(i)), i)
    val reading = mask(h => ports(h).reading(i))
    val lane = Module(new SimulLane(zmmul))
    lane.in := Mux1H(reading, ports.map(_.operands(i)))
    lane.byteWindow := io.byteWindow
    threads.issuePc(i) := Mux1H(grant, contexts.map(_.events.issuePc(i)))
    for (h <- harts) {
      ports(h).grant(i) := grant(h)
      ports(h).result(i) := lane.result
    }
    assert(PopCount(reading) <= 1.U)
  }
  io.issued := PopCount(threads.issue.asUInt)
  assert(PopCount(threads.issue.asUInt) <= 4.U)
}

object GenerateSimul extends App {
  val mul = args.lastOption.contains("zmmul")
  val names = if (mul) args.dropRight(1) else args
  require(names.length == 1 || (names.length == 2 && names.last == "solo"),
    "Expected 1, 2 or 4 harts and optional solo")
  val n = args.head.toInt
  val solo = names.length == 2
  val prefix = if (mul) "generated/zmmul" else "generated"
  val config = if (solo) s"solo$n" else s"simul$n"
  _root_.circt.stage.ChiselStage.emitSystemVerilogFile(
    new RiscvSimul(n, solo, mul), args = Array("--target-dir", s"$prefix/$config"),
    firtoolOpts = Array("--disable-all-randomization", "--strip-debug-info",
      "--lowering-options=disallowLocalVariables,disallowPackedArrays"))
}
