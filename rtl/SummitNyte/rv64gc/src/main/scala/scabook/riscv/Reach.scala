// Licensed under the Solderpad Hardware License v 2.1
package scabook.riscv

import chisel3._
import chisel3.util._

// Keep steering separate from general decode. The RVC predecoder needs
// only C.J, C.BEQZ/C.BNEZ and C.JR/C.JALR for target and link prediction.
// The complete compressed/illegal decoder is *after* the shared queue.
object Steering {
  def apply(x: UInt): UInt = {
    val out = WireDefault(0.U(32.W))
    val j = Cat(Fill(10,x(12)),x(8),x(10,9),x(6),x(7),x(2),x(11),x(5,3),false.B)
    val b = Cat(Fill(5,x(12)),x(6,5),x(2),x(11,10),x(4,3),false.B)
    switch(Cat(x(1,0),x(15,13))) {
      is(13.U) { out := Cat(j(20),j(10,1),j(11),j(19,12),0.U(5.W),111.U(7.W)) }
      is(14.U,15.U) {
        out := Cat(b(12),b(10,5),0.U(5.W),1.U(2.W),x(9,7),0.U(2.W),x(13),
          b(4,1),b(11),99.U(7.W))
      }
      is(20.U) {
        when(!x(6,2).orR && x(11,7).orR) {
          out := Cat(0.U(12.W),x(11,7),0.U(7.W),x(12),103.U(7.W))
        }
      }
    }
    Mux(x(1,0).andR,x,out)
  }
}

case class DeliveryPlan(scan: Int = 16, depth: Int = 48) {
  require(scan == 16 && depth >= scan && depth <= 96)
  val width = log2Ceil(depth)
}
class Arrival(c: GrovePlan) extends Bundle {
  val pc = UInt(64.W)
  val raw = UInt(32.W)
  val target = UInt(64.W)
  val path = new GrovePath(c)
}
class DecodedHead(c: GrovePlan) extends Bundle {
  val op = new Decoded
  val path = new GrovePath(c)
  val allowed = Bool()
}
class DeliveryPort(plan: DeliveryPlan, w: Int, c: GrovePlan) extends Bundle {
  val request = Output(Bool())
  val credit = Input(UInt(5.W))
  val amount = Output(UInt(5.W))
  val in = Output(Vec(plan.scan,new Arrival(c)))
  val consume = Output(UInt(4.W))
  val flush = Output(Bool())
  val fs = Output(Bool())
  val frm = Output(UInt(3.W))
  val decoded = Input(Vec(w,new DecodedHead(c)))
  val grants = Input(UInt(4.W))
  val buffered = Input(UInt((plan.width+1).W))
  val transfers = Output(UInt(2.W))
}

class DecodeCounters extends Bundle {
  val admitted = UInt(5.W)
  val buffered = UInt(7.W)
  val decoded = UInt(4.W)
  val turns = UInt(2.W)
  val decodedBoth = Bool()
}

// One dynamic pool of instruction records. A FIFO of small indices for
// each thread preserves its order across peer stalls, squash and wrap.
// Low and high free-slot priorities cannot overlap because the combined
// admission budget is bounded by the free count at the start of the edge.
class SharedDecode(plan: DeliveryPlan, w: Int, c: GrovePlan, shoal: Boolean = false, inlet: Boolean = false, binary16: Boolean = false, rounds: Boolean = false,
                   fpTransfers: Boolean = false) extends Module {
  require(w==8 || w==10)
  val io = IO(new Bundle {
    val port = Flipped(Vec(2,new DeliveryPort(plan,w,c)))
    val prefer = Input(Bool())
    val stats = Output(new DecodeCounters)
    val precise = if(inlet) Some(Input(Vec(2,Valid(new Arrival(c))))) else None
  })
  val cells = Mem(plan.depth,new Arrival(c))
  val ids = Seq.fill(2)(Mem(plan.depth,UInt(plan.width.W)))
  val harts = 0 until 2
  val head = RegInit(VecInit(Seq.fill(2)(0.U(plan.width.W))))
  val tail = RegInit(VecInit(Seq.fill(2)(0.U(plan.width.W))))
  val used = RegInit(VecInit(Seq.fill(2)(0.U((plan.width+1).W))))
  val occupied = RegInit(VecInit(Seq.fill(2)(0.U(plan.depth.W))))
  val free = ~(occupied(0) | occupied(1))
  val total = PopCount(free)
  val slots = Mux(total > plan.scan.U,plan.scan.U(5.W),total(4,0))
  val ports = io.port
  val heads = Wire(Vec(2,Vec(w,new Arrival(c))))
  // A previously serialized instruction presents its checked word to
  // one of the same decoders. It does not take an entry out of the
  // streaming queue or add a decoder beyond the physical width.
  val request = harts.map { t =>
    val count = used(t) +& ports(t).amount
    io.precise.map(v => Mux(v(t).valid,1.U,count)).getOrElse(count)
  }
  val newly = Wire(Vec(2,UInt(plan.depth.W)))
  assert(!(occupied(0) & occupied(1)).orR)
  for(t <- harts) {
    val x = ports(t)
    val y = ports(1-t)
    val fair = (slots >> 1) +& (slots(0) && io.prefer === t.U)
    x.credit := Mux(x.request,Mux(y.request,fair,slots),0.U)
    assert(x.amount <= x.credit)
    val left = request(1-t)
    val quota = Mux(left < (w/2).U,w.U-left,(w/2).U)
    x.grants := Mux(request(t) < quota,request(t),quota)
    x.buffered := used(t)
    assert(x.consume <= x.grants)
    assert(head(t) < plan.depth.U && tail(t) < plan.depth.U)
    assert(PopCount(occupied(t)) === used(t))
    def wrap(i: UInt,j: UInt) = Ring.add(i,j,plan.depth)
    val old = (0 until w).map(i => ids(t)(wrap(head(t),i.U)))
    val drop = old.zipWithIndex.map { case (k,i) =>
      val stored = i.U < used(t)
      val offset = (i.U-used(t))(3,0)
      heads(t)(i) := Mux(stored,cells(k),x.in(offset))
      if(i==0) io.precise.foreach { v =>
        when(v(t).valid) {
          assert(x.flush && !x.amount.orR && !x.consume.orR && x.grants===1.U)
          heads(t)(0) := v(t).bits
        }
      }
      when(stored) { assert(k < plan.depth.U && occupied(t)(k)) }
      Mux(stored && i.U < x.consume,UIntToOH(k,plan.depth),0.U)
    }.reduce(_ | _)
    var avail = if(t==0) free else Reverse(free)
    val acquire = (0 until plan.scan).map { i =>
      val next = PriorityEncoderOH(avail)
      val dest = if(t==0) next else Reverse(next)
      val id = OHToUInt(dest)
      val save = i.U < x.amount && used(t)+i.U >= x.consume
      when(save) {
        assert(dest.orR)
        ids(t)(wrap(tail(t),i.U)) := id
        cells(id) := x.in(i)
      }
      avail = avail & ~next
      Mux(save,dest,0.U)
    }.reduce(_ | _)
    newly(t) := acquire
    occupied(t) := (occupied(t) & ~drop) | acquire
    head(t) := wrap(head(t),x.consume)
    tail(t) := wrap(tail(t),x.amount)
    used(t) := used(t)+x.amount-x.consume
    when(x.flush) {
      assert(!x.amount.orR && !x.consume.orR)
      head(t) := 0.U; tail(t) := 0.U; used(t) := 0.U; occupied(t) := 0.U
    }
  }
  assert(!(newly(0) & newly(1)).orR)
  // Hart 0 uses decoder indices from the left, hart 1 from the right.
  // Either can claim every lane. Empty slots carry no architectural work.
  for(j <- 0 until w) {
    val k = w-1-j
    val a = j.U < ports(0).grants
    val b = k.U < ports(1).grants
    assert(!(a && b))
    val raw = Mux(a,heads(0)(j),heads(1)(k))
    val f = Mux(a,ports(0).fs,ports(1).fs)
    val frm = Mux(a,ports(0).frm,ports(1).frm)
    val decoded = Wire(new DecodedHead(c))
    val op = decoded.op
    op.pc := raw.pc
    op.raw := raw.raw
    op.inst := Compressed(raw.raw)
    op.prediction := raw.target
    decoded.path := raw.path
    decoded.allowed := op.supported || (f && (op.fpLegal(frm,shoal) ||
      (binary16.B && Delta.arithmetic(op.inst,frm)) || (fpTransfers.B && Fjord.eligible(op)))) ||
      (inlet.B && Inlet.allowed(op.inst,f,frm)) || (rounds.B && Cove.encoded(op.inst))
    when((a || b) && op.control) { assert(op.inst === Steering(raw.raw)) }
    ports(0).decoded(j) := decoded
    ports(1).decoded(k) := decoded
  }
  io.stats.admitted := ports(0).amount +& ports(1).amount
  io.stats.buffered := used(0) +& used(1)
  io.stats.decoded := ports(0).grants +& ports(1).grants
  io.stats.decodedBoth := ports(0).grants.orR && ports(1).grants.orR
  io.stats.turns := ports(0).transfers +& ports(1).transfers
  assert(ports(0).amount +& ports(1).amount <= plan.scan.U)
  assert(ports(0).grants +& ports(1).grants <= w.U)
  assert(ports(0).transfers +& ports(1).transfers <= 2.U)
}
