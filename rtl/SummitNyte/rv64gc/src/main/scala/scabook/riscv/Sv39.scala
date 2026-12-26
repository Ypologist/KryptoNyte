// Licensed under the Solderpad Hardware License v 2.1
package scabook.riscv

import chisel3._
import chisel3.util._

// One accepted beat does one indivisible read/modify/write. The fabric
// supplies the old value independently of write strobes. Data are right
// justified at the addressed byte. An error must suppress every write.
class MemoryPort extends Bundle {
  val valid = Output(Bool())
  val address = Output(UInt(64.W))
  val size = Output(UInt(2.W))
  val write = Output(Bool())
  val data = Output(UInt(64.W))
  val read = Input(UInt(64.W))
  val ready = Input(Bool())
  val error = Input(Bool())
}

class Translation extends Bundle {
  val vpn = UInt(27.W)
  val ppn = UInt(44.W)
  val flags = UInt(8.W)
}

// Blocking shared page walker. Cache superpage translations at 4 KiB
// granularity. Any satp change or SFENCE.VMA flushes both local TLBs.
class MmuPort(p: Summit) extends Bundle {
    val valid = Input(Bool())
    val address = Input(UInt(64.W))
    val exec = Input(Bool())
    val store = Input(Bool())
    val mode = Input(UInt(2.W))
    val status = Input(UInt(64.W))
    val satp = Input(UInt(64.W))
    val flush = Input(Bool())
    val adUpdate = if (p.protectedMemory) Some(Input(Bool())) else None
    val mem = new MemoryPort
    val ready = Output(Bool())
    val pageFault = Output(Bool())
    val accessFault = Output(Bool())
    val addressOut = Output(UInt(64.W))
    val miss = Output(Bool())
    val walking = Output(Bool())
    val secondHit = if(p.lookaside.nonEmpty) Some(Output(Bool())) else None
    val startWalk = if(p.lookaside.nonEmpty) Some(Output(Bool())) else None
}
class Sv39(p: Summit, walkOnly: Boolean = false) extends Module {
  val io = IO(new MmuPort(p))
  val result = if(walkOnly) Some(IO(Output(new Translation))) else None
  io.secondHit.foreach(_ := false.B)
  io.startWalk.foreach(_ := io.miss)
  val vpn = io.address(38,12)
  val offset = io.address(11,0)
  val enabled = io.satp(63) && io.mode =/= 3.U
  val canonical = io.address(63,39) === Fill(25,io.address(38))
  val active = RegInit(false.B)
  val fault = RegInit(false.B)
  val access = RegInit(false.B)
  val at = Reg(UInt(56.W))
  val level = Reg(UInt(2.W))
  val pte = io.mem.read
  val leaf = pte(1) || pte(3)
  val ppn = pte(53,10)
  val mapped = Mux(level === 2.U,Cat(ppn(43,18),vpn(17,0)),
    Mux(level === 1.U,Cat(ppn(43,9),vpn(8,0)),ppn))
  val badAlign = (level === 2.U && ppn(17,0).orR) || (level === 1.U && ppn(8,0).orR)
  def permit(bits: UInt): Bool = {
    val user = bits(4)
    val priv = Mux(io.mode === 0.U,user,!user || (io.status(18) && !io.exec))
    priv && Mux(io.exec,bits(3),Mux(io.store,bits(2),bits(1) || (io.status(19) && bits(3))))
  }
  val needsUpdate = !pte(6) || (io.store && !pte(7))
  val adFault = !io.adUpdate.getOrElse(true.B) && needsUpdate
  val invalid = !pte(0) || pte(63,54).orR || (!pte(1) && pte(2)) ||
    Mux(leaf,badAlign || adFault || !permit(pte),level === 0.U || pte(7,6).orR || pte(4))
  val updated = pte | Mux(io.store,"hc0".U,"h40".U)
  io.mem.valid := active
  io.mem.address := at
  io.mem.size := 3.U
  io.mem.write := active && !invalid && leaf && ((!pte(6)) || (io.store && !pte(7)))
  io.mem.data := updated
  val fill = active && io.mem.ready && !io.mem.error && !invalid && leaf
  def tlb(n: Int, isFetch: Boolean): (Bool,Translation) = {
    val idx = if (n == 1) 0.U else vpn(log2Ceil(n)-1,0)
    val arr = Reg(Vec(n,new Translation))
    val mask = RegInit(0.U(n.W))
    val line = arr(idx)
    when(fill && io.exec === isFetch.B) {
      arr(idx).vpn := vpn
      arr(idx).ppn := mapped
      arr(idx).flags := updated(7,0)
      mask := mask | UIntToOH(idx,n)
    }
    when(io.flush) { mask := 0.U }
    (mask(idx) && line.vpn === vpn,line)
  }
  val (hit,line) = if (walkOnly) {
    val r = Reg(new Translation)
    when(fill) { r.vpn := vpn; r.ppn := mapped; r.flags := updated(7,0) }
    result.get := r
    (RegNext(fill,false.B),r)
  } else {
    val (ih,it) = tlb(p.iTlb,true)
    val (dh,dt) = tlb(p.dTlb,false)
    val l = Mux(io.exec,it,dt)
    (Mux(io.exec,ih,dh) && (!io.store || l.flags(7)),l)
  }
  val bad = enabled && (!canonical || (hit && !permit(line.flags)))
  io.ready := !active && (!enabled || hit || bad || fault || access)
  io.pageFault := bad || fault
  io.accessFault := access
  io.addressOut := Mux(enabled,Cat(line.ppn,offset),io.address)
  io.miss := io.valid && !io.ready && !active
  io.walking := active
  fault := false.B
  access := false.B
  when(io.miss) {
    at := Cat(io.satp(43,0),vpn(26,18),0.U(3.W))
    level := 2.U
    active := true.B
  }
  when(active) {
    assert(io.valid && !io.flush)
    when(io.mem.ready) {
      when(io.mem.error || invalid || leaf) {
        active := false.B
        fault := !io.mem.error && invalid
        access := io.mem.error
      }.otherwise {
        val index = Mux(level === 2.U,vpn(17,9),vpn(8,0))
        at := Cat(ppn,index,0.U(3.W))
        level := level - 1.U
      }
    }
  }
}
