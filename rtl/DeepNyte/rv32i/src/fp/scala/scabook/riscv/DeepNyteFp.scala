// Licensed under the Solderpad Hardware License v 2.1
package scabook.riscv

import chisel3._
import chisel3.util._

/** Flow32 + F/D. One ordered byte-addressed scratchpad transaction per edge.
  * Double transfers extend the low data word with the adjacent high word.
  * The responder must validate the complete transfer before changing RAM.
  */
class DeepNyteFp extends Module {
  val io = IO(new CoreIO(4))
  val wide = IO(Output(Bool()))
  val highIn = IO(Input(UInt(32.W)))
  val highOut = IO(Output(UInt(32.W)))
  val trace = IO(Output(new Bundle {
    val launch = Bool()
    val bypass = Bool()
    val cancel = Bool()
    val commit = Bool()
    val write = Bool()
    val data = UInt(64.W)
    val fcsr = UInt(8.W)
  }))
  val core = Module(new RiscvSpeculative(DeepWindow.mulflow, floating = true))
  io <> core.io
  val events = IO(Output(new Events(DeepWindow.mulflow)))
  events := core.events
  val port = core.fp.get
  def arithmetic(i: UInt): Bool =
    X.member(i(6,0),67,71,75,79) || (i(6,0) === 83.U && i(31,27) <= 2.U)
  def bit(index: UInt, enable: Bool): UInt = Mux(enable,UIntToOH(index,32),0.U)

  val fcsr = RegInit(0.U(8.W))
  val fs = RegInit(0.U(2.W))
  val architectural = RegInit(VecInit(Seq.fill(32)(0.U(64.W))))
  val speculative = Reg(Vec(32,UInt(64.W)))
  val busy = RegInit(0.U(32.W))

  // A second view of the same ROB, not an independently allocated window.
  // Launch in FP program order. A non-arithmetic slot blocks younger FP
  // until retirement, including CSR writes that could change rounding.
  val words = Reg(Vec(8,Vec(4,UInt(32.W))))
  val pending = RegInit(0.U(32.W))
  val finished = RegInit(0.U(32.W))
  val results = Reg(Vec(32,UInt(69.W)))
  val base = Cat(port.head,0.U(2.W))
  val rotated = (Cat(pending,pending) >> base)(31,0)
  val slot = base + PriorityEncoder(rotated)
  val inst = words(slot(4,2))(slot(1,0))
  val dest = inst(11,7)
  val pipe = Module(new FmaPipe(10)).io
  val out = pipe.out.bits
  val wb = pipe.out.valid
  val wbFd = out.tag(4,0)
  val wbSlot = out.tag(9,5)
  val blocked = busy & ~bit(wbFd,wb)
  val src = Seq(inst(19,15),inst(24,20),inst(31,27))
  val fused = inst(6,0) =/= 83.U
  val hazard = blocked(dest) || blocked(src(0)) || blocked(src(1)) || (fused && blocked(src(2)))
  val launch = pending.orR && arithmetic(inst) && !hazard && !port.cleanup
  def forward(s: UInt): Bool = wb && wbFd === s
  def read(s: UInt): UInt = Mux(forward(s),out.data,speculative(s))
  pipe.valid := launch
  pipe.inst := inst
  pipe.frm := fcsr(7,5)
  pipe.cancel := port.cleanup
  pipe.a := read(src(0))
  pipe.b := read(src(1))
  pipe.c := read(src(2))
  pipe.tag := Cat(slot,dest)
  trace.launch := launch
  trace.bypass := launch && (forward(src(0)) || forward(src(1)) || (fused && forward(src(2))))
  trace.cancel := port.cleanup && (busy.orR || finished.orR)
  when(wb) {
    assert(busy(wbFd) && !finished(wbSlot))
    speculative(wbFd) := out.data
    results(wbSlot) := Cat(out.flags,out.data)
  }
  when(port.mask.orR) { words(port.row) := port.words }

  // Capture the in-order request before feeding the assist and LSU. D7's
  // prefix holds this terminal stable until its result or trap is accepted.
  val held = RegInit(false.B)
  val capture = port.valid && !held
  val i = RegEnable(port.inst,capture)
  val arg = RegEnable(port.operand,capture)
  val tag = RegEnable(port.tag,capture)
  val a = RegEnable(architectural(port.inst(19,15)),capture)
  val b = RegEnable(architectural(port.inst(24,20)),capture)
  val fn = i(31,27)
  val fd = i(11,7)
  val op = i(6,0)
  val f3 = i(14,12)
  val load = op === 7.U
  val store = op === 39.U
  val memory = load || store
  val csr = op === 115.U
  val arith = arithmetic(i)
  val assist = !memory && !arith && !csr
  val unit = Module(new FloatingLane(externalFma = true)).io
  unit.inst := i
  unit.frm := fcsr(7,5)
  unit.a := a
  unit.b := b
  unit.c := 0.U
  unit.x := arg
  val rv64 = op === 83.U && ((X.member(fn,24,26) && i(21)) ||
    (i(25) && (fn === 30.U || (fn === 28.U && !f3.orR))))

  // Unprivileged FP state plus only the machine FS field needed for test
  // startup. Unsupported CSR addresses and reserved encodings trap.
  val addr = i(31,20)
  val status = addr === "h300".U
  val old = MuxLookup(addr,0.U(32.W))(Seq(
    1.U -> fcsr(4,0), 2.U -> fcsr(7,5), 3.U -> fcsr,
    "h300".U -> Cat(fs.andR,0.U(16.W),fs,0.U(13.W))))
  val value = Mux(f3(2),i(19,15),arg)
  val change = f3(1,0) === 1.U || i(19,15).orR
  val next = MuxLookup(f3(1,0),value)(Seq(2.U -> (old | value),3.U -> (old & ~value)))
  val config = MuxLookup(addr,next(7,0))(Seq(
    1.U -> Cat(fcsr(7,5),next(4,0)), 2.U -> Cat(next(2,0),fcsr(4,0))))
  val legal = Mux(csr, f3(1,0).orR && (status || (fs.orR && X.member(addr,1,2,3))),
    fs.orR && Mux(memory,X.member(f3,2,3),unit.legal && !rv64))
  unit.start := held && assist && legal
  val double = f3 === 3.U
  val misaligned = !io.byteWindow && (arg(1,0).orR || (double && arg(2)))
  val transfer = held && memory && legal && !misaligned
  wide := transfer && double
  highOut := b(63,32)
  when(transfer) {
    assert(!core.io.mem.valid)
    io.mem.valid := true.B
    io.mem.addr := arg
    io.mem.wdata := Mux(store,b(31,0),0.U)
    io.mem.mask := Mux(store,15.U,0.U)
  }
  val loaded = Cat(Mux(double,highIn,"hffffffff".U),io.mem.rdata)
  port.ready := held && (!legal || csr ||
    Mux(memory,misaligned || io.mem.ready,Mux(arith,finished(tag),unit.done)))
  port.cause := MuxCase(Cause.none,Seq(
    !legal -> Cause.illegal,
    (memory && misaligned) -> Mux(store,Cause.storeMisaligned,Cause.loadMisaligned),
    (memory && io.mem.error) -> Mux(store,Cause.storeAccess,Cause.loadAccess)))
  port.tval := Mux(!legal,i,arg)
  port.result := Mux(csr,old,unit.result(31,0))
  when(capture) { held := true.B }
  when(held) {
    assert(port.valid && port.tag === tag && port.inst === i && !port.cleanup)
    when(port.ready) { held := false.B }
  }

  val commit = port.valid && port.ready && port.cause === Cause.none
  val write = commit && (load || arith || (assist && !unit.toInt))
  val data = Mux(load,loaded,Mux(arith,results(tag)(63,0),unit.result))
  val flags = Mux(arith,results(tag)(68,64),Mux(assist,unit.flags,0.U))
  val updated = Mux(csr && change && !status,config,fcsr | flags)
  trace.commit := commit
  trace.write := write
  trace.data := data
  trace.fcsr := Mux(commit,updated,fcsr)
  when(commit) {
    fcsr := updated
    when(csr && status && change) { fs := next(14,13) }
      .elsewhen(write || flags.orR || (csr && change && !status)) { fs := 3.U }
    when(write) {
      architectural(fd) := data
      when(!arith) { speculative(fd) := data }
    }
    when(!arith) { assert(pending(tag) && !busy.orR && !launch && !wb) }
  }

  val arriving = (port.mask << Cat(port.row,0.U(2.W)))(31,0)
  pending := (pending & ~bit(slot,launch) & ~bit(tag,commit && !arith)) | arriving
  finished := (finished | bit(wbSlot,wb)) & ~bit(tag,commit && arith)
  busy := blocked | bit(dest,launch)
  // Cleanup follows the redirecting/faulting edge. All older effects are
  // already architectural. No pending assist or speculative store can escape.
  when(port.cleanup || reset.asBool) {
    pending := 0.U
    finished := 0.U
    busy := 0.U
    speculative := Mux(reset.asBool,0.U.asTypeOf(architectural),architectural)
  }
}

object GenerateDeepFp extends App {
  _root_.circt.stage.ChiselStage.emitSystemVerilogFile(
    new DeepNyteFp, args = Array("--target-dir","generated/fp"),
    firtoolOpts = Array("--disable-all-randomization","--strip-debug-info",
      "--lowering-options=disallowLocalVariables,disallowPackedArrays"))
}
