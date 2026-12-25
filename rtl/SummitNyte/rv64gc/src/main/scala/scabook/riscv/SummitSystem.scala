// Licensed under the Solderpad Hardware License v 2.1
package scabook.riscv
import chisel3._
import chisel3.util._

class ParallelIO(w: Int) extends Bundle {
  val enable = Input(Bool())
  val fetch = new FetchBlock(w)
  val data = Vec(w,new MemoryPort)
  val commits = Output(Vec(w,new Retirement))
  val stats = Output(new WindowStats(w))
}

// The precise control supplies the sole architectural register file and
// instruction counter. At any one edge exactly one path may advance the PC.
class SummitSystem(p: Summit) extends Module {
  val w = p.width.dispatch / p.threads
  val io = IO(new PlatformIO)
  val wide = IO(new ParallelIO(w))
  val control = Module(new SummitHart(p,w))
  val engine = Module(new Window(p))
  control.io <> io
  engine.io.h <> control.window.get
  engine.io.enable := wide.enable
  wide.fetch <> engine.io.fetch
  wide.data <> engine.io.data
  wide.stats := engine.io.stats
  wide.commits := engine.io.h.commit
  val fast = engine.io.h.commit.map(_.valid).reduce(_ || _)
  assert(!fast || (!io.retire.valid && !io.trap.valid && !io.mem.valid))
  assert(!wide.fetch.valid || !io.fetch.valid)
}
