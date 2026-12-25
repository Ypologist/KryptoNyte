// Licensed under the Solderpad Hardware License v 2.1
package scabook.riscv

import chisel3._
import chisel3.util._

// The eight sectors of a 64-byte region are independently tagged and
// interleaved by word. This is a data-capacity model with more metadata
// than a shared line tag. A miss transfers one 8-byte sector.
class Probe extends Bundle {
  val valid = Bool()
  val addr = UInt(64.W)
  val store = Bool()
  val size = UInt(2.W)
  val data = UInt(64.W)
}

class SectorLine extends Bundle {
  val tag = UInt(61.W)
  val data = UInt(64.W)
  val valid = Bool()
}

class Sectors(c: Cache) extends Module {
  require(c.ports == 1 && c.line == 8*c.banks)
  val sets = c.setsPerBank * c.banks
  val idx = log2Ceil(sets)
  val low = log2Ceil(c.banks)
  val io = IO(new Bundle {
    val key = Input(UInt(61.W))
    val hit = Output(Bool())
    val value = Output(UInt(64.W))
    val update = Flipped(Valid(new SectorLine))
    val ready = Output(Bool())
  })
  val cursor = RegInit(0.U((idx+1).W))
  val init = !cursor(idx)
  io.ready := !init
  when(init) { cursor := cursor+1.U }
  val rr = RegInit(0.U(log2Ceil(c.ways).max(1).W))
  val lines = Seq.fill(c.ways)(Mem(sets,new SectorLine))
  def index(tag: UInt): UInt = tag(idx+low-1,low)
  val read = lines.map(_(index(io.key)))
  val ways = read.map(e => e.valid && e.tag===io.key)
  io.hit := ways.reduce(_ || _) && !init
  io.value := Mux1H(ways,read.map(_.data))
  // All store invalidations replace the relevant set with invalid tags.
  // This conservative policy needs no second read port for tag lookup.
  val value = io.update.bits
  for (k <- lines.indices) {
    when(init) {
      lines(k)(cursor(idx-1,0)) := 0.U.asTypeOf(new SectorLine)
    }.elsewhen(io.update.valid && (!value.valid || rr===k.U)) {
      lines(k)(index(value.tag)) := value
    }
  }
  when(io.update.valid && value.valid) {
    rr := Mux(rr===(c.ways-1).U,0.U,rr+1.U)
  }
  when(!init) { assert(PopCount(ways) <= 1.U) }
}

class BankCounters extends Bundle {
  val load = Bool()
  val store = Bool()
  val hit = Bool()
  val fill = Bool()
  val l2 = Bool()
  val forward = Bool()
  val full = Bool()
  val outstanding = UInt(8.W)
  val stalled = Bool()
  val buffer = Bool()
}

// One demand lookup and one backing beat per bank. The independent lookup
// may start a read miss before retirement but no speculative store enters
// the one-entry write-through buffer. Sectors are always in ordinary DRAM.
class DataBank(p: Summit) extends Module {
  val l1 = p.l1d
  val l2 = p.l2
  val depth = l1.mshrs / l1.banks
  require(l1.banks==l2.banks && depth>=1 && depth<=255 && l1.mshrs%l1.banks==0)
  require(l2.mshrs>=l1.mshrs)
  val io = IO(new Bundle {
    val probe = Input(new Probe)
    val accept = Input(Bool())
    val ready = Output(Bool())
    val data = Output(UInt(64.W))
    val ram = new MemoryPort
    val invalidate = Flipped(Valid(UInt(61.W)))
    val idle = Output(Bool())
    val stats = Output(new BankCounters)
  })
  val first = Module(new Sectors(l1)).io
  val second = Module(new Sectors(l2)).io
  val q = io.probe
  val key = q.addr(63,3)
  val init = !first.ready || !second.ready
  val buffer = Reg(new Probe)
  val store = RegInit(false.B)
  val fifo = Module(new Queue(UInt(61.W),depth)).io
  val present = RegInit(0.U(depth.W))
  val ids = Reg(Vec(depth,UInt(61.W)))
  val source = fifo.deq.bits
  val matching = VecInit(ids.map(_===key)).asUInt & present
  val releasing = VecInit(ids.map(_===source)).asUInt & present
  val allocated = PriorityEncoderOH(~present)
  first.key := key
  second.key := source
  val same = store && buffer.addr(63,3) === key
  val covered = same && buffer.addr === q.addr && buffer.size >= q.size
  val lookup = q.valid && !init && !io.invalidate.valid
  val miss = lookup && !q.store && !first.hit && !same && !matching.orR
  fifo.enq.valid := miss
  fifo.enq.bits := key
  val put = fifo.enq.fire
  val pending = fifo.deq.valid
  val secondHit = pending && second.hit
  val readBeat = pending && !secondHit && !store
  val ram = io.ram
  ram.valid := store || readBeat
  ram.write := store
  ram.address := Mux(store,buffer.addr,Cat(source,0.U(3.W)))
  ram.data := buffer.data
  ram.size := Mux(store,buffer.size,3.U)
  val drained = store && ram.ready
  val refill = !store && (secondHit || (readBeat && ram.ready))
  fifo.deq.ready := refill
  val fillData = Mux(secondHit,second.value,ram.read)
  // A stalled refill retains bus ownership and its address. A draining
  // store can be replaced, but cannot overtake a read beat in progress.
  val available = !matching.orR && (!store || drained) && !readBeat
  // Avoid two simultaneous writes to either tag RAM. A store may replace
  // a draining buffer, but waits one edge for an unrelated refill.
  io.ready := lookup && Mux(q.store,available && !refill,
    Mux(same,covered,first.hit))
  val push = io.accept && q.store
  val mask = VecInit("hff".U(64.W),"hffff".U(64.W),"hffffffff".U(64.W),~0.U(64.W))(q.size)
  io.data := Mux(covered,buffer.data,first.value >> (q.addr(2,0) << 3)) & mask
  when(drained) { store := false.B }
  when(push) { buffer := q; store := true.B }
  for (i <- ids.indices) { when(put && allocated(i)) { ids(i) := key } }
  present := (present & ~Mux(refill,releasing,0.U)) | Mux(put,allocated,0.U)
  when(put) { assert(allocated.orR && !matching.orR) }
  when(refill) { assert(PopCount(releasing)===1.U) }
  when(ram.valid && ram.ready) { assert(!ram.error) }
  when(io.accept) { assert(io.ready) }
  val updateKey = Mux(io.invalidate.valid,io.invalidate.bits,Mux(push,key,source))
  for ((level,i) <- Seq(first,second).zipWithIndex) {
    level.update.valid := io.invalidate.valid || push || (refill && (i==0).B) ||
      (refill && !secondHit)
    level.update.bits.tag := updateKey
    level.update.bits.data := fillData
    level.update.bits.valid := refill
  }
  io.idle := !store && !pending && !init
  when(io.invalidate.valid) { assert(io.idle && !push && !put) }
  io.stats.load := io.accept && !q.store
  io.stats.store := push
  io.stats.hit := io.stats.load && !covered
  io.stats.fill := refill
  io.stats.l2 := secondHit && refill
  io.stats.forward := io.stats.load && covered
  io.stats.full := miss && !fifo.enq.ready
  io.stats.outstanding := fifo.count
  io.stats.stalled := ram.valid && !ram.ready
  io.stats.buffer := store
}
