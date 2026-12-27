// Licensed under the Solderpad Hardware License v 2.1
package scabook.riscv

import chisel3._
import chisel3.util._

case class RelayPlan(entries: Int = 256, confidence: Int = 3) {
  require(isPow2(entries) && entries >= 8 && entries <= 4096)
  require(confidence > 0 && confidence <= 7)
}

// Per-hart, pin-selectable policies: bit 0 last value, bit 1 last store.
// The actual operand checks never depend on predictor table contents.
class RelayHistory extends Bundle {
  val pc = UInt(64.W)
  val value = UInt(64.W)
  val producer = UInt(64.W)
  val stable = UInt(3.W)
  val linked = UInt(3.W)
}
class RelayProducer extends Bundle {
  val pc = UInt(64.W)
  val size = UInt(2.W)
  val address = UInt(64.W)
}
class RelaySource(tb: Int) extends Bundle {
  val pc = UInt(64.W)
  val size = UInt(2.W)
  val phys = UInt(tb.W)
}
class RelayGuess extends Bundle {
  val vp = Bool()
  val mr = Bool()
  val producer = UInt(64.W)
  val value = UInt(64.W)
  def valid = vp || mr
}
class RelayEvents extends Bundle {
  val value = UInt(4.W)
  val rename = UInt(4.W)
  val verifiedV = UInt(4.W)
  val verifiedR = UInt(4.W)
  val wrongV = UInt(4.W)
  val wrongR = UInt(4.W)
  val wrongAddr = UInt(4.W)
  val consumers = UInt(4.W)
}

// Local to one packed history. A rename *copies* the value of an older
// store's physical data name at allocation. Keeping the load's own tag
// avoids extending the producer's lifetime or changing the free ring.
// Neither address has to be ready. A different path still executes the
// original load, checks all older stores and handles faults and snoops.
class Relay(plan: RelayPlan, n: Int, depth: Int, tb: Int, w: Int) {
  val table = Mem(plan.entries,new RelayHistory)
  val valid = RegInit(0.U(plan.entries.W))
  val tags = Mem(depth,new RelaySource(tb))
  val guesses = Mem(n,new RelayGuess)
  val prior = RegInit(0.U.asTypeOf(Valid(new RelayProducer)))
  val guess = Wire(Vec(w,new RelayGuess))
  val witness = Wire(Vec(w,Valid(new RelayProducer)))
  val check = Wire(Vec(w,new RelayGuess))
  val badLink = Wire(Vec(w,Bool()))
  val reject = Wire(Vec(w,Bool()))
  val tentative = RegInit(0.U((n+64).W))

  def index(pc: UInt): UInt = {
    val b = log2Ceil(plan.entries)
    pc(b,1) ^ pc(2*b,b+1)
  }
  def suggest(j: Int, mode: UInt, op: Decoded, src: RelaySource,
              available: Bool, data: UInt): Unit = {
    val i = index(op.pc)
    val h = table(i)
    val known = op.load && op.loadResult && valid(i) && h.pc === op.pc
    val g = guess(j)
    g.mr := mode(1) && known && available && src.size === op.func(1,0) &&
      h.producer === src.pc && h.linked >= plan.confidence.U
    g.vp := mode(0) && known && !g.mr && h.stable >= plan.confidence.U
    g.value := Mux(g.mr,data,h.value)
    g.producer := src.pc
  }

  // Store identity means the immediate preceding dynamic store. The
  // prefix carries through older stores retiring on this very edge.
  // Reject even a coincidental equal value at the wrong address.
  def verify(j: Int, k: UInt, op: Decoded, addr: UInt, actual: UInt): Bool = {
    val g = guesses(k)
    val s = witness(j)
    check(j) := g
    badLink(j) := g.mr && !(s.valid && s.bits.pc === g.producer &&
      s.bits.address === addr && s.bits.size === op.func(1,0))
    reject(j) := op.load && g.valid && (badLink(j) || g.value =/= actual)
    reject(j)
  }

  // One update per hart per clock, oldest successful integer load.
  // A replay or serial handoff invalidates all learned state before
  // execution can move to a new protection domain.
  def train(clear: Bool, accepted: Seq[Bool], ops: Seq[Decoded],
            addr: Seq[UInt], values: Seq[UInt]): Unit = {
    val sel = PriorityEncoderOH(VecInit(accepted).asUInt).asBools
    val op = Mux1H(sel,ops)
    val data = Mux1H(sel,values)
    val prev = Mux1H(sel,witness.toSeq)
    val related = prev.valid && prev.bits.address === Mux1H(sel,addr) &&
      prev.bits.size === op.func(1,0)
    val i = index(op.pc)
    val old = table(i)
    val exact = valid(i) && old.pc === op.pc
    def inc(v: UInt) = Mux(v.andR,v,v+1.U)
    val update = Wire(new RelayHistory)
    update.pc := op.pc
    update.value := data
    update.producer := prev.bits.pc
    update.stable := Mux(exact && data === old.value,inc(old.stable),0.U)
    update.linked := Mux(!related,0.U,
      Mux(exact && old.producer === prev.bits.pc,inc(old.linked),1.U))
    when(sel.reduce(_ || _)) {
      table(i) := update
      valid := valid | UIntToOH(i,plan.entries)
    }
    when(clear) { valid := 0.U }
  }
}
