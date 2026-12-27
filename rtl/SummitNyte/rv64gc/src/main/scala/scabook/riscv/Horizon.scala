// Licensed under the Solderpad Hardware License v 2.1
package scabook.riscv

import chisel3._
import chisel3.util._

case class HorizonPlan(entries: Int = 512, depth: Int = 4) {
  require(isPow2(entries) && entries >= 16 && entries <= 4096)
  require(isPow2(depth) && depth >= 2 && depth <= 16)
}

class HorizonRoute extends Bundle {
  val pc = UInt(64.W)
  val second = UInt(64.W)
  val after = UInt(64.W)
}

class HorizonEvents extends Bundle {
  val ahead = Bool()
  val accept = Bool()
  val hit = Bool()
  val repair = Bool()
  val restart = Bool()
  val bubble = Bool()
  val full = Bool()
  val saved = UInt(5.W)
  val dropped = UInt(5.W)
}

class HorizonPort extends Bundle {
  val enable = Input(Bool())
  val events = Output(new HorizonEvents)
}

// Stage A reads one hint using its own cursor, independently of the
// instruction cache. A descriptor is purely virtual. It cannot translate,
// read memory, allocate a link or update speculative direction history.
// Stage B checks the head PC before fetch and the second target before
// admission. The final next PC from B authorizes the following descriptor.
class Horizon(c: HorizonPlan) extends Module {
  val io = IO(new Bundle {
    val control = new HorizonPort
    val live = Input(Bool())
    val clear = Input(Bool())
    val accept = Input(Bool())
    val actual = Input(new HorizonRoute)
    val offer = Output(Valid(new HorizonRoute))
  })
  val active = io.control.enable && io.live
  val slots = Reg(Vec(c.depth,new HorizonRoute))
  val matched = Reg(Vec(c.depth,Bool()))
  val head = RegInit(0.U(log2Ceil(c.depth).W))
  val tail = RegInit(0.U(log2Ceil(c.depth).W))
  val count = RegInit(0.U(log2Ceil(c.depth+1).W))
  val cursor = Reg(UInt(64.W))
  val pc = Mux(count.orR,cursor,io.actual.pc)
  val bits = log2Ceil(c.entries)
  def index(x: UInt) = x(bits,1) ^ x(2*bits,bits+1)
  val table = Mem(c.entries,new HorizonRoute)
  val valid = RegInit(0.U(c.entries.W))
  val k = index(pc)
  val record = table(k)
  val hit = valid(k) && record.pc === pc
  val next = Wire(new HorizonRoute)
  next.pc := pc
  next.second := Mux(hit,record.second,pc+64.U)
  // Sixteen instructions occupy at most one 64-byte sector. The next
  // group need not start at that boundary, even on a straight-line path.
  next.after := Mux(hit,record.after,pc+64.U)
  val front = slots(head)
  io.offer.bits := front
  io.offer.valid := count.orR && front.pc === io.actual.pc
  val take = active && io.accept
  val wrong = take && front.after =/= io.actual.after
  val purge = io.clear || wrong || !active
  // Do not reuse a just-freed slot when the array is full. This keeps
  // the producer's capacity decision independent of late consumption.
  val enter = active && count < c.depth.U && !purge
  when(enter) {
    slots(tail) := next
    matched(tail) := hit
    cursor := next.after
    tail := tail+1.U
  }
  when(take) {
    assert(io.offer.valid)
    val key = index(io.actual.pc)
    table(key) := io.actual
    valid := valid | UIntToOH(key,c.entries)
    head := head+1.U
  }
  count := count + enter.asUInt - take.asUInt
  when(purge) { head := 0.U; tail := 0.U; count := 0.U }
  when(active && count.orR) { assert(io.offer.valid) }
  assert(count <= c.depth.U)
  assert((head+count)(log2Ceil(c.depth)-1,0) === tail)
  val e = io.control.events
  e.ahead := enter
  e.accept := take
  e.hit := take && matched(head)
  e.repair := wrong
  e.restart := io.control.enable && io.clear && count.orR
  e.bubble := active && !io.clear && !count.orR
  e.full := active && count === c.depth.U
  e.saved := count
  e.dropped := Mux(purge,count-take.asUInt,0.U)
}
