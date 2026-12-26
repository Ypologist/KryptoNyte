// Licensed under the Solderpad Hardware License v 2.1
package scabook.riscv

import chisel3._
import chisel3.util._

case class Lookaside(instructions: Int=64, data: Int=112, sets: Int=512,
                     ways: Int=6, walkers: Int=4, sv48: Boolean=false) {
  require(instructions >= 2 && data >= 2 && isPow2(sets) && sets >= 2 && ways >= 2)
  require(walkers >= 1 && walkers <= 4)
}

// A pool belongs to one address space. A context switch or SFENCE.VMA
// invalidates every way. The precise hart offers one request at a time.
// The four-input test top exercises parallel walks in the same tables.
class TerraceMmu(p: Summit, n: Int) extends Module {
  val cfg = p.lookaside.get
  require(n >= 1 && n <= cfg.walkers)
  val io = IO(Vec(n,new MmuPort(p)))
  val flush = io.map(_.flush).reduce(_ || _)
  val vpn = io.map(x => VirtualPage.key(p,x.address))
  val done = Wire(Vec(n,Bool()))
  val write = Wire(Vec(n,new Translation(p)))
  val selected = PriorityEncoderOH(done.asUInt)
  val incoming = Mux1H(selected.asBools,write)
  val exec = Mux1H(selected.asBools,io.map(_.exec))
  val update = done.asUInt.orR && !flush
  // Multiple finishes may retire on an edge. Retain one refill, never
  // throttle a second completed translation merely to write a cache.
  def fully(entries: Int, fetch: Boolean): Seq[(Bool,Translation)] = {
    val active = RegInit(0.U(entries.W))
    val table = Reg(Vec(entries,new Translation(p)))
    val rr = RegInit(0.U(log2Ceil(entries).W))
    def find(key: UInt) = VecInit(table.map(_.vpn===key)).asUInt & active
    val matching = find(incoming.vpn)
    val put = Mux(matching.orR,OHToUInt(matching),rr)
    when(update && exec===fetch.B) {
      table(put) := incoming
      active := active | UIntToOH(put,entries)
      when(!matching.orR) { rr := Ring.add(rr,1.U,entries) }
    }
    when(flush) { active := 0.U }
    vpn.map { key =>
      val hits = find(key)
      (hits.orR,Mux1H(hits.asBools,table))
    }
  }
  val i = fully(cfg.instructions,true)
  val d = fully(cfg.data,false)
  val sb = log2Ceil(cfg.sets)
  def index(k: UInt) = k(sb-1,0)
  val arrays = Seq.fill(cfg.ways)(Mem(cfg.sets,new Translation(p)))
  val valid = Seq.fill(cfg.ways)(RegInit(0.U(cfg.sets.W)))
  val first = RegInit(0.U(log2Ceil(cfg.ways).W))
  val row = index(incoming.vpn)
  val exists = VecInit(arrays.indices.map(k => valid(k)(row) &&
    arrays(k)(row).vpn===incoming.vpn)).asUInt
  val vacant = VecInit(valid.map(v => !v(row))).asUInt
  val use = Mux(exists.orR,OHToUInt(exists),Mux(vacant.orR,PriorityEncoder(vacant),first))
  for(k <- arrays.indices) {
    when(update && use === k.U) {
      arrays(k)(row) := incoming
      valid(k) := valid(k) | UIntToOH(row,cfg.sets)
    }
    when(flush) { valid(k) := 0.U }
  }
  when(update && !vacant.orR && !exists.orR) { first := Ring.add(first,1.U,cfg.ways) }
  for(k <- 0 until n) {
    val x = io(k)
    val a = x.address
    val enable = x.satp(63) && x.mode =/= 3.U
    val canonical = VirtualPage.canonical(p,a,x.satp)
    val r = index(vpn(k))
    val ways = arrays.map(_(r))
    val matching = VecInit(ways.indices.map(j => valid(j)(r) && ways(j).vpn === vpn(k))).asUInt
    val l2 = Mux1H(matching.asBools,ways)
    val l1 = Mux(x.exec,i(k)._2,d(k)._2)
    def clean(t: Translation) = !x.store || t.flags(7)
    val hit = Mux(x.exec,i(k)._1,d(k)._1) && clean(l1)
    val slow = RegInit(false.B)
    val walk = RegInit(false.B)
    val cached = slow && !walk && matching.orR && clean(l2)
    val w = Module(new Sv39(p,walkOnly=true))
    val t = w.io
    t.valid := slow && !cached
    t.address := a
    t.exec := x.exec
    t.store := x.store
    t.status := x.status
    t.mode := x.mode
    t.satp := x.satp
    t.adUpdate.foreach(_ := x.adUpdate.get)
    t.flush := flush
    x.mem <> t.mem
    val result = Mux(slow,l2,l1)
    val b = result.flags
    val priv = Mux(x.mode===0.U,b(4),!b(4) || (x.status(18) && !x.exec))
    val allow = priv && Mux(x.exec,b(3),Mux(x.store,b(2),b(1) || (x.status(19) && b(3))))
    val bypass = !enable || !canonical
    val fresh = slow && !cached
    x.ready := Mux(slow,cached || t.ready,bypass || hit)
    x.pageFault := Mux(fresh,t.pageFault,enable && (!canonical || ((hit || cached) && !allow)))
    x.accessFault := fresh && t.accessFault
    x.addressOut := Mux(!enable,a,Mux(fresh,t.addressOut,Cat(result.ppn,a(11,0))))
    x.miss := x.valid && !slow && !bypass && !hit
    x.walking := slow
    x.secondHit.get := cached
    x.startWalk.get := fresh && !walk
    when(x.miss) { slow := true.B }
    when(fresh) { walk := true.B }
    when(slow && x.ready) { slow := false.B; walk := false.B }
    when(slow) { assert(x.valid && !flush) }
    when(x.valid) { assert(x.satp===io(0).satp) }
    done(k) := x.valid && slow && x.ready && !x.pageFault && !x.accessFault
    write(k) := Mux(cached,l2,w.result.get)
  }
}
