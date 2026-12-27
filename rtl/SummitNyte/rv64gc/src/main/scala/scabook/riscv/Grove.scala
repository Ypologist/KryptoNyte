// Licensed under the Solderpad Hardware License v 2.1
package scabook.riscv

import chisel3._
import chisel3.util._

// A teaching TAGE-SC design. The 4 geometric histories, allocation rule,
// thresholds and table geometry are our own choices, not vendor parameters.
// The PC is halfword addressed. Only conditional outcomes enter history.
case class GrovePlan(entries: Int = 1024, lengths: Seq[Int] = Seq(4,12,36,108),
                     cairn: Boolean = false) {
  require(isPow2(entries) && entries >= 128 && entries <= 4096)
  require(lengths.size == 4 && lengths.head > 0 && lengths == lengths.distinct.sorted)
  val bits = log2Ceil(entries)
  val width = lengths.last
}

class GrovePath(c: GrovePlan) extends Bundle {
  val before = UInt(c.width.W)
  val provider = UInt(3.W) // zero means local
  val alternate = Bool()
  val base = Bool()
  val choice = Bool()
  val tage = Bool()
  val corrected = Bool()
}

class GroveCount(w: Int) extends Bundle {
  val branches = UInt(w.W)
  val taken = UInt(w.W)
  val wrong = UInt(w.W)
  val localWrong = UInt(w.W)
  val tageWrong = UInt(w.W)
  val scWrong = UInt(w.W)
  val fixed = UInt(w.W)
  val harmed = UInt(w.W)
  val provider = UInt(w.W)
  val alternate = UInt(w.W)
  val trained = Bool()
  val repaired = Bool()
}

class GroveEntry extends Bundle {
  val tag = UInt(10.W)
  val score = UInt(3.W)
  val useful = Bool()
}

// Parallel reads model ports explicitly. A lookup needs four tagged reads
// and three signed counters. Training uses one extra read, never one global
// read arbitrated among predictions. Physical table realization is separate.
class Grove(c: GrovePlan) {
  private val tables = c.lengths.indices
  private val correctors = 0 until 3
  private val bank = tables.map(_ => Mem(c.entries,new GroveEntry))
  private val valid = tables.map(_ => RegInit(0.U(c.entries.W)))
  private val sc = correctors.map(_ => Mem(c.entries,SInt(5.W)))
  private val seen = correctors.map(_ => RegInit(0.U(c.entries.W)))
  def step(h: UInt, bit: Bool): UInt = Cat(h(c.width-2,0),bit)
  private def fold(h: UInt, n: Int, w: Int): UInt =
    (0 until n by w).map(i => h((i+w-1).min(n-1),i).pad(w)).reduce(_ ^ _)

  // The highest matching history wins. A newly allocated weak and
  // unproven entry defers to the next shorter match, or to the local table.
  class Lookup(pc: UInt, h: UInt, local: Bool) {
    val a = pc(31,1)
    val hash = a ^ (a >> c.bits)
    val index = c.lengths.map(n => (hash ^ fold(h,n,c.bits))(c.bits-1,0))
    val tag = c.lengths.map(n => (hash ^ fold(h,n,10) ^ (fold(h,n,9) << 1))(9,0))
    val data = tables.map(i => bank(i)(index(i)))
    val hit = tables.map(i => valid(i)(index(i)) && data(i).tag === tag(i))
    val owner = tables.map(i => hit(i) && !hit.drop(i+1).foldLeft(false.B)(_ || _))
    val top = Mux1H(owner,tables.map(i => (i+1).U(3.W)))
    val best = Mux1H(owner,data)
    val short = tables.map(i => hit(i) && (i+1).U < top)
      .zip(data).foldLeft(local) { case (a,(ok,d)) => Mux(ok,d.score(2),a) }
    val answer = Mux(top.orR,best.score(2),local)
    val uncertain = !top.orR || best.score === 3.U || best.score === 4.U
    val alt = top.orR && uncertain && !best.useful
    val guess = Mux(alt,short,answer)
    val slot = correctors.map(i => index(i) ^ guess.asUInt)
    val score = correctors.map(i => Mux(seen(i)(slot(i)),sc(i)(slot(i)),0.S(5.W)))
    val weight = Mux(uncertain,2.S(5.W),8.S(5.W))
    val sum = score.foldLeft(Mux(guess,weight,-weight))(_ +& _)
    val corrected = Mux(sum >= 5.S || sum <= (-5).S, sum > 0.S, guess)
    val path = Wire(new GrovePath(c))
    path.before := h
    path.provider := top
    path.alternate := alt
    path.base := local
    path.choice := local
    path.tage := guess
    path.corrected := corrected
  }

  // Recompute one retiring branch's indices from its original prefix
  // using current table state. All the other retiring conditionals
  // still contribute to history. There is only one training port.
  def update(enable: Bool, pc: UInt, h: UInt, local: Bool, actual: Bool): Unit = {
    val l = new Lookup(pc,h,local)
    val wrong = l.guess =/= actual
    val longer = tables.map(i => i.U >= l.top)
    val replaceable = tables.map(i => longer(i) && (!valid(i)(l.index(i)) || !l.data(i).useful))
    val allocation = PriorityEncoderOH(VecInit(replaceable).asUInt)
    for(i <- tables) {
      val k = l.index(i)
      val live = valid(i)(k)
      val curr = l.data(i)
      val next = WireDefault(curr)
      val install = wrong && allocation(i)
      val age = wrong && !allocation.orR && longer(i) && live
      when(l.owner(i)) {
        val x = curr.score
        next.score := Mux(actual,Mux(x.andR,x,x+1.U),Mux(x.orR,x-1.U,x))
        when(l.answer =/= l.short) { next.useful := l.answer === actual }
      }.elsewhen(install) {
        next.tag := l.tag(i)
        next.score := Mux(actual,4.U,3.U)
        next.useful := false.B
      }.elsewhen(age) { next.useful := false.B }
      when(enable && (l.owner(i) || install || age)) {
        bank(i)(k) := next
        valid(i) := valid(i) | UIntToOH(k,c.entries)
      }
    }
    val low = l.sum < 12.S && l.sum > (-12).S
    for(i <- correctors) {
      val k = l.slot(i)
      val x = l.score(i)
      when(enable && (low || (l.corrected =/= actual))) {
        sc(i)(k) := Mux(actual,Mux(x === 15.S,x,x+1.S),Mux(x === (-16).S,x,x-1.S))
        seen(i) := seen(i) | UIntToOH(k,c.entries)
      }
    }
  }
}

class CairnUpdate(c: GrovePlan, w: Int) extends Bundle {
  val writer = UInt(w.W)
  val before = UInt(c.width.W)
}

class GroveControl(c: GrovePlan, w: Int) extends Bundle {
  val selection = if(c.cairn) Some(Input(new CairnUpdate(c,w))) else None
  val mode = Input(UInt(2.W)) // 0 local, 1 TAGE, 2 TAGE-SC
  val committed = Input(UInt(c.width.W))
  val restart = Input(UInt(c.width.W))
  val out = Output(Vec(w,new GrovePath(c)))
}
