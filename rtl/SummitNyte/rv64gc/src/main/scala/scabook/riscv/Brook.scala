// Licensed under the Solderpad Hardware License v 2.1
package scabook.riscv

import chisel3._
import chisel3.util._

// One private predictor in each packed context. Learn on the retirement
// stream. Trigger on a returned value, without waiting for its retirement.
// The outcome is a read hint, never a CPU response or an ordering credit.
class BrookLoad extends Bundle {
  val pc = UInt(64.W)
  val address = UInt(64.W)
  val value = UInt(64.W)
  val size = UInt(2.W)
}
class BrookHint extends Bundle {
  val address = UInt(64.W)
  val graph = Bool()
  val valid = Bool()
  val guarded = Bool()
  val collision = Bool()
}
class Brook(w: Int, entries: Int = 64) extends Module {
  require(isPow2(entries) && entries >= 4 && w >= 2)
  val io = IO(new Bundle {
    val retire = Input(Vec(w, Valid(new BrookLoad)))
    val response = Input(Vec(w, Valid(new BrookLoad)))
    val device = Input(UInt(61.W))
    val clear = Input(Bool())
    val mode = Input(UInt(2.W))
    val hint = Output(new BrookHint)
  })
  val count = log2Ceil(entries)
  def key(pc: UInt) = pc(count,1) ^ pc(2*count,count+1)
  def page(a: UInt) = a(63,12)
  def line(a: UInt) = a(63,6)
  def bump(n: UInt) = Mux(n.andR,n,n+1.U)
  def index(x: BrookLoad) = !x.value(63,24).orR
  def offset(x: BrookLoad, size: UInt) = (x.value(23,0) << size).pad(64)
  class Pattern extends Bundle {
    val producer = UInt(64.W)
    val consumer = UInt(64.W)
    val scale = UInt(2.W)
    val base = UInt(64.W)
    val region = UInt(52.W)
    val trust = UInt(2.W)
  }
  class Stream extends Bundle {
    val pc = UInt(64.W)
    val previous = UInt(64.W)
    val delta = UInt(64.W)
    val trust = UInt(2.W)
  }
  val patterns = Reg(Vec(entries,new Pattern))
  val streams = Reg(Vec(entries,new Stream))
  val graphLive = RegInit(0.U(entries.W))
  val strideLive = RegInit(0.U(entries.W))
  val prior = Reg(Valid(new BrookLoad))
  val mask = VecInit(io.retire.map(_.valid)).asUInt
  val oldest = PriorityEncoderOH(mask)
  val remainder = mask & ~oldest
  val first = Mux1H(oldest.asBools,io.retire.map(_.bits))
  val second = Mux1H(PriorityEncoderOH(remainder).asBools,io.retire.map(_.bits))
  when(mask.orR) {
    prior.bits := Mux1H(Reverse(PriorityEncoderOH(Reverse(mask))).asBools,io.retire.map(_.bits))
    prior.valid := true.B
    // One stride-table update per clock, sampled on the oldest load.
    val k = key(first.pc)
    val s = streams(k)
    val delta = first.address - s.previous
    val same = strideLive(k) && first.pc === s.pc
    strideLive := strideLive | UIntToOH(k,entries)
    s.trust := Mux(same && delta === s.delta,bump(s.trust),0.U)
    s.delta := Mux(same,delta,0.U)
    s.previous := first.address
    s.pc := first.pc
  }
  // Adjacent retired loads, including a pair split across two cycles.
  // One training port. A candidate must keep repeating the relation
  // address(A[index]) - (index << log2(sizeof(A[0]))) = base.
  val across = prior.valid && index(prior.bits) && prior.bits.pc =/= first.pc
  val producer = Mux(across,prior.bits,first)
  val consumer = Mux(across,first,second)
  when(mask.orR && (across || remainder.orR) && index(producer) && producer.pc =/= consumer.pc) {
    val k = key(producer.pc)
    val p = patterns(k)
    val base = consumer.address - offset(producer,consumer.size)
    val same = graphLive(k) && p.producer === producer.pc && p.consumer === consumer.pc &&
      p.base === base && p.scale === consumer.size
    graphLive := graphLive | UIntToOH(k,entries)
    p.producer := producer.pc
    p.consumer := consumer.pc
    p.base := base
    p.scale := consumer.size
    p.region := page(consumer.address)
    p.trust := Mux(same,bump(p.trust),0.U)
  }
  when(io.clear || reset.asBool) {
    graphLive := 0.U
    strideLive := 0.U
    prior.valid := false.B
  }
  // Two logical tables, one response read each. Suppress the entire device
  // line. Require a match to a previously accessed physical page even in
  // the bare, uniformly permitted DRAM aperture. Never initiate a walk.
  val returns = VecInit(io.response.map(_.valid)).asUInt
  val r = Mux1H(PriorityEncoderOH(returns).asBools,io.response.map(_.bits))
  val k = key(r.pc)
  val g = patterns(k)
  val s = streams(k)
  val consumerAddr = g.base + offset(r,g.scale)
  val strideAddr = r.address + s.delta
  val active = returns.orR && !io.clear
  def allowed(a: UInt) =
    a(63,28) === 8.U && line(a) =/= io.device(60,3) && line(a) =/= line(r.address)
  val graph = active && io.mode(1) && graphLive(k) && r.pc === g.producer &&
    g.trust.andR && index(r)
  val stride = active && io.mode(0) && strideLive(k) && r.pc === s.pc &&
    s.trust.andR && s.delta.orR && line(strideAddr) =/= line(r.address)
  val indirect = graph && page(consumerAddr) === g.region && allowed(consumerAddr)
  val linear = stride && page(strideAddr) === page(r.address) && allowed(strideAddr)
  val h = io.hint
  h.valid := indirect || linear
  h.graph := indirect
  h.address := Cat(Mux(indirect,line(consumerAddr),line(strideAddr)),0.U(6.W))
  h.guarded := (graph && !indirect) || (stride && !linear)
  h.collision := indirect && linear
  when(h.valid) { assert(allowed(h.address) && active) }
}
