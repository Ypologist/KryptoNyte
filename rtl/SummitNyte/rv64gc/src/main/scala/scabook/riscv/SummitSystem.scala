// Licensed under the Solderpad Hardware License v 2.1
package scabook.riscv
import chisel3._
import chisel3.util._

class ParallelIO(w: Int, p: Summit) extends Bundle {
  val enable = Input(Bool())
  val fetch = new FetchBlock(w)
  val deviceWord = if(p.packing.nonEmpty) Some(Input(UInt(61.W))) else None
  val extra = if(p.packing.exists(_.second)) Some(new FetchBlock(w)) else None
  val data = Vec(w,new MemoryPort)
  val commits = Output(Vec(w,new Retirement))
  val stats = Output(new WindowStats(w,p.packing.nonEmpty))
}

// The precise control supplies the sole architectural register file and
// instruction counter. At any one edge exactly one path may advance the PC.
class SummitSystem(p: Summit) extends Module {
  val w = p.width.dispatch / p.threads
  val io = IO(new PlatformIO(p.lookaside.nonEmpty))
  val wide = IO(new ParallelIO(w,p))
  val control = Module(new SummitHart(p,w))
  val engine = if(p.packing.nonEmpty) Module(new PackedWindow(p)).io else Module(new Window(p)).io
  control.io <> io
  engine.h <> control.window.get
  engine.enable := wide.enable
  wide.fetch <> engine.fetch
  engine.deviceWord.foreach(_ := wide.deviceWord.get)
  wide.extra.foreach(_ <> engine.extra.get)
  wide.data <> engine.data
  wide.stats := engine.stats
  wide.commits := engine.h.commit
  val fast = engine.h.commit.map(_.valid).reduce(_ || _)
  assert(!fast || (!io.retire.valid && !io.trap.valid && !io.mem.valid))
  assert(!wide.fetch.valid || !io.fetch.valid)
}
