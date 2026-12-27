// Licensed under the Solderpad Hardware License v 2.1
package scabook.riscv

import chisel3._
import chisel3.util._

// One precise CSR boundary per hart. Interrupts are sampled between
// instructions, never in the middle of a store or page-table update.
class Privilege(protectedMemory: Boolean = false, sv48: Boolean = false, inlet: Boolean = false) extends Module {
  val io = IO(new Bundle {
    val hart = Input(UInt(64.W))
    val time = Input(UInt(64.W))
    val pending = Input(UInt(12.W))
    val inst = Input(UInt(32.W))
    val source = Input(UInt(64.W))
    val commit = Input(Bool())
    val retired = Input(UInt(5.W))
    val trap = Input(new Trap)
    val dirty = Input(Bool())
    val vectors = if(inlet) Some(new VStatePort) else None
    val flags = Input(UInt(5.W))
    val legal = Output(Bool())
    val csr = Output(UInt(64.W))
    val status = Output(UInt(64.W))
    val satp = Output(UInt(64.W))
    val frm = Output(UInt(3.W))
    val mode = Output(UInt(2.W))
    val interrupt = Output(UInt(64.W))
    val vector = Output(UInt(64.W))
    val epc = Output(UInt(64.W))
    val invalidate = Output(Bool())
    val adUpdate = Output(Bool())
    val protection = if (protectedMemory) Some(Output(new Protection)) else None
  })
  val mode = RegInit(3.U(2.W))
  val mstatus = RegInit(0.U(64.W))
  val medeleg = RegInit(0.U(64.W))
  val mideleg = RegInit(0.U(64.W))
  val mie = RegInit(0.U(64.W))
  val mipSoft = RegInit(0.U(64.W))
  val mtvec = RegInit(0.U(64.W))
  val stvec = RegInit(0.U(64.W))
  val mscratch = RegInit(0.U(64.W))
  val sscratch = RegInit(0.U(64.W))
  val mepc = RegInit(0.U(64.W))
  val sepc = RegInit(0.U(64.W))
  val mcause = RegInit(0.U(64.W))
  val scause = RegInit(0.U(64.W))
  val mtval = RegInit(0.U(64.W))
  val stval = RegInit(0.U(64.W))
  val mcounteren = RegInit(0.U(64.W))
  val scounteren = RegInit(0.U(64.W))
  val inhibit = RegInit(0.U(64.W))
  val satp = RegInit(0.U(64.W))
  val fcsr = RegInit(0.U(8.W))
  val cycle = RegInit(0.U(64.W))
  val instret = RegInit(0.U(64.W))
  when(!inhibit(0)) { cycle := cycle + 1.U }
  when(!inhibit(2)) { instret := instret + io.retired }
  val vm = if(inlet) "h600".U(64.W) else 0.U(64.W)
  val sMask = "h00000000000c6122".U(64.W) | vm
  val mMask = "h00000000007e79aa".U(64.W) | vm
  val status = mstatus | "h0000000a00000000".U | Cat(mstatus(14,13).andR || (inlet.B && mstatus(10,9).andR),0.U(63.W))
  val mip = mipSoft | io.pending
  io.status := status
  io.mode := mode
  io.satp := satp
  io.frm := fcsr(7,5)
  val mGlobal = mode =/= 3.U || status(3)
  val sGlobal = mode === 0.U || (mode === 1.U && status(1))
  val irqs = mie & mip & (Mux(mGlobal,~mideleg,0.U) | Mux(sGlobal,mideleg,0.U))
  val priority = Seq(11,3,7,9,1,5)
  io.interrupt := Mux(irqs.orR, Cat(true.B,0.U(59.W),PriorityMux(priority.map(n => irqs(n) -> n.U(4.W)))),0.U)
  val t = io.trap
  val delegated = mode =/= 3.U && Mux(t.cause(63),mideleg,medeleg)(t.cause(5,0))
  val tv = Mux(delegated,stvec,mtvec)
  io.vector := (tv & ~3.U(64.W)) + Mux(tv(0) && t.cause(63),t.cause(5,0) << 2,0.U)
  val ins = io.inst
  val idx = ins(31,20)
  val f = ins(14,12)
  val source = Mux(f(2),ins(19,15),io.source)
  val sret = ins === "h10200073".U
  val mret = ins === "h30200073".U
  val fence = ins(31,25) === 9.U && ins(14,7) === 0.U && ins(6,0) === 115.U
  val wfi = ins === "h10500073".U
  val isCsr = ins(6,0) === 115.U && f(1,0).orR
  val write = f(1,0) === 1.U || ins(19,15).orR
  val misa = "h800000000014112d".U(64.W) // RV64 ACDFIMSU
  val readable = WireDefault(false.B)
  val old = WireDefault(0.U(64.W))
  def csrResult(base: UInt): UInt =
    MuxLookup(f(1,0),source)(Seq(2.U -> (base | source),3.U -> (base & ~source)))
  val value = csrResult(old)
  val update = io.commit && isCsr && write
  def entry(addr: Int, get: UInt)(put: UInt => Unit): Unit = {
    when(idx === addr.U) {
      old := get
      readable := true.B
      when(update) { put(value) }
    }
  }
  def rw(addr: Int, reg: UInt): Unit = entry(addr,reg)(v => reg := v)
  def view(addr: Int, get: UInt): Unit = entry(addr,get)(_ => ())
  def aligned(v: UInt) = v & ~1.U(64.W)
  def modify(base: UInt, mask: UInt, next: UInt) = (base & ~mask) | (next & mask)
  entry(1,fcsr(4,0))(v => fcsr := Cat(fcsr(7,5),v(4,0)))
  entry(2,fcsr(7,5))(v => fcsr := Cat(v(2,0),fcsr(4,0)))
  entry(3,fcsr)(v => fcsr := v(7,0))
  entry(0x100,status & ("h80000003000c6122".U | vm))(v => mstatus := modify(mstatus,sMask,v))
  entry(0x104,mie & mideleg)(v => mie := modify(mie,mideleg,v))
  entry(0x105,stvec)(v => stvec := v & ~2.U(64.W))
  entry(0x106,scounteren)(v => scounteren := v & 7.U)
  rw(0x140,sscratch)
  entry(0x141,sepc)(v => sepc := aligned(v))
  rw(0x142,scause)
  rw(0x143,stval)
  entry(0x144,mip & mideleg)(v => mipSoft := modify(mipSoft,mideleg & 2.U,v))
  entry(0x180,satp)(v => when(v(63,60) === 0.U || v(63,60) === 8.U || (sv48.B && v(63,60) === 9.U)) {
    // Match Spike readback of ASID/PPN for Bare (unspecified fields).
    satp := (if (protectedMemory) v else Mux(v(63),v,0.U))
  })
  entry(0x300,status)(v => mstatus := (v & mMask) & Mux(v(12,11) === 2.U,~"h1800".U(64.W),~0.U(64.W)))
  view(0x301,misa)
  entry(0x302,medeleg)(v => medeleg := v & "hb3ff".U)
  entry(0x303,mideleg)(v => mideleg := v & "h222".U)
  entry(0x304,mie)(v => mie := v & "haaa".U)
  entry(0x305,mtvec)(v => mtvec := v & ~2.U(64.W))
  entry(0x306,mcounteren)(v => mcounteren := v & 7.U)
  if (protectedMemory) {
    val ad = RegInit(false.B)
    entry(0x30a,ad << 61)(v => ad := v(61))
    io.adUpdate := ad
    val rules = RegInit(0.U.asTypeOf(new Protection))
    io.protection.get := rules
    for (g <- 0 until 2) {
      entry(0x3a0 + g*2,Cat(rules.cfg.slice(g*8,g*8+8).reverse)) { value =>
        for (j <- 0 until 8) {
          val k = g*8+j
          val b = value(j*8+7,j*8)
          when(!rules.cfg(k)(7)) {
            rules.cfg(k) := b & Mux(b(0),"h9f".U,"h9d".U)
          }
        }
      }
    }
    for (k <- 0 until 16) {
      val nextTOR = if (k==15) false.B else rules.cfg(k+1)(7) && rules.cfg(k+1)(4,3)===1.U
      entry(0x3b0+k,rules.address(k)) { value =>
        when(!rules.cfg(k)(7) && !nextTOR) { rules.address(k) := value(53,0) }
      }
    }
  } else {
    io.adUpdate := true.B
    view(0x30a,0.U)
  }
  entry(0x320,inhibit)(v => inhibit := v & 5.U)
  rw(0x340,mscratch)
  entry(0x341,mepc)(v => mepc := aligned(v))
  rw(0x342,mcause)
  rw(0x343,mtval)
  // Privileged ISA, Machine Interrupt Registers (SEIP). The CSR read for
  // rd sees software OR the controller. Only software participates in the
  // read-modify-write, or an unrelated timer update can latch a UART IRQ.
  entry(0x344,mip)(_ => mipSoft := csrResult(mipSoft) & "h222".U)
  rw(0xb00,cycle)
  rw(0xb02,instret)
  view(0xc00,cycle)
  view(0xc01,io.time)
  view(0xc02,instret)
  view(0xf11,0.U)
  view(0xf12,0.U)
  view(0xf13,0.U)
  view(0xf14,io.hart)
  view(0xf15,0.U)
  val mc = mcounteren(idx(5,0))
  val sc = scounteren(idx(5,0))
  val deniedCounter = idx(11,5) === "h60".U && mode =/= 3.U && (!mc || (mode === 0.U && !sc))
  val sAllowed = mode === 3.U || (mode === 1.U && !mstatus(20))
  val fpCsr = X.member(idx,1,2,3)
  val vCsr = inlet.B && X.member(idx,8,9,10,15,0xc20,0xc21,0xc22)
  val vDirty = WireDefault(false.B)
  io.vectors.foreach { v =>
    val state = Reg(new VConfig)
    val vx = RegInit(0.U(3.W))
    when(reset.asBool) {
      state.start := 0.U
      state.vl := 0.U
      state.bits := (BigInt(1)<<63).U
    }.elsewhen(v.set.valid) { state := v.set.bits }
      .elsewhen(v.advance.valid) { state.start := v.advance.bits }
    entry(8,state.start)(n => state.start := n(3,0))
    entry(9,vx(0))(n => vx := Cat(vx(2,1),n(0)))
    entry(10,vx(2,1))(n => vx := Cat(n(1,0),vx(0)))
    entry(15,vx)(n => vx := n(2,0))
    view(0xc20,state.vl)
    view(0xc21,state.bits)
    view(0xc22,16.U)
    v.current := state
    vDirty := v.set.valid || v.advance.valid || (update && vCsr)
    assert(!v.set.valid || !v.advance.valid)
  }
  io.legal := Mux(isCsr,readable && mode >= idx(9,8) && !(write && idx(11,10).andR) &&
    !(vCsr && !mstatus(10,9).orR) && !(fpCsr && !mstatus(14,13).orR) && !(idx === "h180".U && !sAllowed) && !deniedCounter,
    (sret && (mode === 3.U || (mode === 1.U && !mstatus(22)))) ||
      (mret && mode === 3.U) || (wfi && (mode === 3.U || (mode === 1.U && !mstatus(21)))) ||
      (fence && sAllowed))
  io.epc := Mux(sret,sepc,mepc)
  io.csr := old
  io.invalidate := io.commit && (fence || (isCsr && idx === "h180".U && write))
  val fDirty = io.dirty || (update && fpCsr)
  when(fDirty || vDirty) {
    mstatus := mstatus | Mux(fDirty,"h6000".U,0.U) | Mux(vDirty,vm,0.U)
    when(io.dirty) { fcsr := fcsr | io.flags }
  }
  when(io.commit && sret) {
    mode := mstatus(8)
    mstatus := modify(mstatus,"h20122".U(64.W), (mstatus(5) << 1) | "h20".U)
  }
  when(io.commit && mret) {
    val dest = mstatus(12,11)
    mode := dest
    mstatus := modify(mstatus,"h21888".U(64.W),
      (mstatus(7) << 3) | "h80".U | Mux(dest === 3.U,mstatus & "h20000".U,0.U))
  }
  when(t.valid) {
    assert(!io.commit)
    when(delegated) {
      mode := 1.U
      sepc := t.pc
      scause := t.cause
      stval := t.tval
      mstatus := modify(mstatus,"h122".U(64.W), (mode(0) << 8) | (mstatus(1) << 5))
    }.otherwise {
      mode := 3.U
      mepc := t.pc
      mcause := t.cause
      mtval := t.tval
      mstatus := modify(mstatus,"h1888".U(64.W), (mode << 11) | (mstatus(3) << 7))
    }
  }
}
