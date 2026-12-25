// Licensed under the Solderpad Hardware License v 2.1
package scabook.riscv

import chisel3._
import chisel3.util._

// Whole-line refill, up to two adjacent lines for a misaligned fetch packet.
// Interleave successive lines across banks. Each context has a private quota.
// A FENCE.I scrubs all local tags, including for aliases of a modified page.
class FetchCache(c: Cache, contexts: Int, w: Int) extends Module {
  require(c.line==64 && c.banks/contexts>=2 && c.ports==1 && c.mshrs>=contexts)
  val banks = c.banks/contexts
  val sets = c.setsPerBank
  val sb = log2Ceil(sets)
  val bb = log2Ceil(banks)
  val io = IO(new Bundle {
    val request = Flipped(new FetchBlock(w))
    val block = new FetchBlock(16)
    val invalidate = Input(Bool())
    val refill = Output(Bool())
    val split = Output(Bool())
  })
  val req = io.request
  val scrub = RegInit(0.U((sb+1).W))
  val clearing = !scrub(sb)
  val first = req.address(63,6)
  val second = first+1.U
  val split = req.address(5,0) > (64-w*4).U && req.address(63,6) =/= (BigInt("8fffffff",16)>>6).U
  val hit = Wire(Vec(banks,Bool()))
  val data = Wire(Vec(banks,UInt(512.W)))
  val a = first(bb-1,0)
  val b = second(bb-1,0)
  val found = hit(a) && (!split || hit(b))
  val line = Mux(hit(a),second,first)
  io.block.valid := req.valid && !found && !clearing && !io.invalidate
  io.block.address := Cat(line,0.U(6.W))
  io.refill := io.block.valid && io.block.ready
  io.split := req.valid && split
  req.ready := found && !clearing && !io.invalidate
  req.bits := (Cat(data(b),data(a)) >> (req.address(5,0)<<3))(32*w-1,0)
  when(clearing) { scrub := scrub + 1.U }
  when(io.invalidate) { scrub := 0.U }
  for (k <- 0 until banks) {
    val index = Mux(a===k.U,first,second)
    val which = index(bb+sb-1,bb)
    val write = io.refill && line(bb-1,0) === k.U
    val rr = RegInit(0.U(log2Ceil(c.ways).max(1).W))
    val candidates = (0 until c.ways).map { j =>
      val tags = Mem(sets,UInt(59.W))
      val values = Mem(sets,UInt(512.W))
      when(clearing) { tags(scrub(sb-1,0)) := 0.U }
        .elsewhen(write && rr === j.U) {
          tags(which) := Cat(true.B,line)
          values(which) := io.block.bits
        }
      (tags(which)===Cat(true.B,index),values(which))
    }
    when(write) { rr := Mux(rr===(c.ways-1).U,0.U,rr+1.U) }
    hit(k) := candidates.map(_._1).reduce(_ || _)
    data(k) := Mux1H(candidates)
  }
}
