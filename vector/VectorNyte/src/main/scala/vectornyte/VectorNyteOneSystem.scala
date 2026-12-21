// Licensed under the Solderpad Hardware License v 2.1
// See: https://solderpad.org/licenses/SHL-2.1/
package vectornyte

import chisel3._
import chisel3.util._

/** Bring-up system with 4 KiB of unified little-endian scratchpad.
  * Preload aligned words while reset is asserted. Tie allowRequest high and
  * extraCycles low for a response one cycle after each request.
  */
class VectorNyteOneSystem extends Module {
  val io = IO(new Bundle {
    val host = new Bundle {
      val addr = Input(UInt(32.W))
      val write = Input(Bool())
      val wdata = Input(UInt(32.W))
      val rdata = Output(UInt(32.W))
    }
    val allowRequest = Input(Bool())
    val extraCycles = Input(UInt(4.W))
    val status = Output(new HartStatus)
    val trace = Output(new PipelineTrace)
  })
  val core = Module(new VectorNyteOne)
  io.status := core.io.status
  io.trace := core.io.trace

  val ram = Mem(1024, Vec(4, UInt(8.W)))
  def mapped(addr: UInt): Bool =
    addr(31, 12) === (VectorNyteOne.ResetPc >> 12).U && addr(1, 0) === 0.U
  def read(addr: UInt): UInt = Mux(mapped(addr), ram(addr(11, 2)).asUInt, 0.U)
  core.io.imem_rdata := read(core.io.imem_addr)
  io.host.rdata := read(io.host.addr)

  val mem = core.io.mem
  val req = mem.req.bits
  val pending = RegInit(false.B)
  val delay = RegInit(0.U(4.W))
  val error = Reg(Bool())
  val data = Reg(UInt(32.W))
  mem.req.ready := !reset.asBool && !pending && io.allowRequest
  mem.resp.valid := pending && delay === 0.U
  mem.resp.bits.data := data
  mem.resp.bits.error := error
  when(mem.req.fire) {
    pending := true.B
    delay := io.extraCycles
    data := read(req.addr)
    error := !mapped(req.addr)
  }.elsewhen(mem.resp.fire) {
    pending := false.B
  }.elsewhen(pending && delay =/= 0.U) {
    delay := delay - 1.U
  }

  val preload = reset.asBool && io.host.write
  val writeAddr = Mux(preload, io.host.addr, req.addr)
  val writeData = Mux(preload, io.host.wdata, req.data)
  val mask = Mux(preload, 15.U, req.mask)
  when(mapped(writeAddr) && (preload || (mem.req.fire && req.write))) {
    ram.write(writeAddr(11, 2), writeData.asTypeOf(Vec(4, UInt(8.W))), mask.asBools)
  }
}

object GenerateVectorNyteOneSystem extends App {
  _root_.circt.stage.ChiselStage.emitSystemVerilogFile(new VectorNyteOneSystem, args = Array("--target-dir", "synth"))
}
