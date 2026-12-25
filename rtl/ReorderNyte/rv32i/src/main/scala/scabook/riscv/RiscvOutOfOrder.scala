// Licensed under the Solderpad Hardware License v 2.1
package scabook.riscv

import chisel3._
import chisel3.util._

class TaggedOperand extends Bundle {
  val pending = Bool()
  val tag = UInt(2.W)
  val value = UInt(32.W)
}

class ReorderEntry extends Bundle {
  val op = new Op
  val a = new TaggedOperand
  val b = new TaggedOperand
  val executed = Bool()
  val result = new Result
}

class ExecutionEvent extends Bundle {
  val valid = Bool()
  val pc = UInt(32.W)
  val tag = UInt(2.W)
  val head = UInt(2.W)
  val occupancy = UInt(3.W)
  val skippedOlder = Bool()
}

/** ReorderNyte. Dispatch one, execute the oldest ready operation, commit one.
  * The four reorder slots double as reservation stations and physical names.
  * Only the head may touch the data port or change architectural state.
  */
class RiscvOutOfOrder(zmmul: Boolean = false) extends Module {
  val io = IO(new CoreIO(1))
  val execution = IO(Output(new ExecutionEvent))
  val slots = 0 until 4
  val q = Reg(Vec(4, new ReorderEntry))
  val head = RegInit(0.U(2.W))
  val count = RegInit(0.U(3.W))
  def tag(age: UInt): UInt = (head + age)(1, 0)
  val tail = tag(count)
  val empty = count === 0.U
  val full = count === 4.U
  val registers = RegInit(VecInit(Seq.fill(32)(0.U(32.W))))
  val halted = RegInit(false.B)
  val trap = RegInit(0.U.asTypeOf(new Trap))
  val pc = RegInit("h80000000".U(32.W))
  val paused = RegInit(false.B)
  io.fetchPc := pc
  io.halted := halted
  io.trap := trap

  // Commit. Address generation may run early, but the memory request first
  // becomes visible after every older instruction has committed successfully.
  val oldest = q(head)
  val result = oldest.result
  val finished = !empty && oldest.executed
  val access = finished && result.memory && result.cause === Cause.none
  val loaded = Access(io.mem, access, result, io.byteWindow)
  val waiting = access && !io.mem.ready
  val fault = finished && !waiting && (result.cause =/= Cause.none || (access && io.mem.error))
  val wb = io.retire(0)
  wb.valid := finished && !waiting && !fault
  wb.pc := result.pc
  wb.inst := result.inst
  wb.rd := result.rd
  wb.data := Mux(result.load, loaded, result.data)
  wb.taken := result.taken
  when(wb.valid) {
    head := head + 1.U
    when(wb.rd =/= 0.U) { registers(wb.rd) := wb.data }
  }
  when(fault) {
    halted := true.B
    trap.pc := result.pc
    trap.cause := Mux(access, Mux(result.load, Cause.loadAccess, Cause.storeAccess), result.cause)
    trap.tval := result.tval
  }

  // Select by age, never by physical slot number. A completed address
  // does not wake a load's consumers. They await the successful response.
  val order = slots.map(i => tag(i.U))
  val active = slots.map(i => i.U < count)
  val pending = slots.map(i => active(i) && !q(order(i)).executed)
  val ready = slots.map { i =>
    val e = q(order(i))
    pending(i) && !e.a.pending && !e.b.pending
  }
  val issue = ready.reduce(_ || _) && !fault && !halted
  val chosen = PriorityMux(ready, order)
  val issuing = q(chosen)
  val computed = Scalar.execute(issuing.op, issuing.a.value, issuing.b.value, io.byteWindow, zmmul = zmmul)
  val forward = issue && !computed.load && computed.rd =/= 0.U && computed.cause === Cause.none
  execution.valid := issue
  execution.pc := issuing.op.pc
  execution.tag := chosen
  execution.head := head
  execution.occupancy := count
  execution.skippedOlder := issue && chosen =/= PriorityMux(pending, order)
  when(issue) {
    q(chosen).executed := true.B
    q(chosen).result := computed
    when(issuing.op.control && computed.cause === Cause.none) {
      when(computed.taken) { pc := computed.target }
      paused := false.B
    }
  }

  // Wake existing consumers before their producer's tag can be recycled.
  // Issue reads registered operands, so there is no same-cycle ALU chain.
  for (i <- slots; src <- Seq(q(i).a, q(i).b)) {
    when(src.pending && forward && src.tag === chosen) {
      src.pending := false.B
      src.value := computed.data
    }
    when(src.pending && wb.valid && src.tag === head) {
      src.pending := false.B
      src.value := wb.data
    }
  }

  // Resolve the youngest older writer of each source *before* allocating
  // the destination. WAW and WAR never change a consumer's physical name.
  def rename(rs: UInt, used: Bool): TaggedOperand = {
    val src = WireDefault(0.U.asTypeOf(new TaggedOperand))
    src.value := registers(rs)
    for (i <- slots) {
      val id = order(i)
      val producer = q(id)
      when(used && active(i) && producer.op.writes && producer.op.dec.rd === rs) {
        val atCommit = wb.valid && id === head
        val atExecute = forward && id === chosen
        val stored = producer.executed && !producer.result.load && producer.result.cause === Cause.none
        src.tag := id
        src.pending := !(atCommit || atExecute || stored)
        src.value := Mux(atCommit, wb.data, Mux(atExecute, computed.data, producer.result.data))
      }
    }
    src
  }

  val op = Scalar.decode(pc, io.fetch(0), zmmul)
  val dispatch = !full && !paused && !fault && !halted
  val a = rename(op.dec.rs1, op.useA)
  val b = rename(op.dec.rs2, op.useB)
  when(dispatch) {
    q(tail).op := op
    q(tail).a := a
    q(tail).b := b
    q(tail).executed := false.B
    pc := pc + 4.U
    // No dispatch past an unresolved transfer. Even a resolved younger
    // transfer cannot make an instruction visible ahead of an older fault.
    paused := op.control || op.cause =/= Cause.none
  }
  when(fault) {
    count := 0.U
  }.elsewhen(dispatch =/= wb.valid) {
    count := Mux(dispatch, count + 1.U, count - 1.U)
  }
  io.issued := issue
  io.block := MuxCase(Block.full, Seq(
    (fault || halted) -> Block.stop, waiting -> Block.waitMem,
    (paused && !issue) -> Block.control, empty -> Block.fill, !issue -> Block.raw))

  // A source waiting on a recycled or younger name would be a silent
  // dependence violation. Subtraction wraps modulo four like the tags.
  for (i <- slots; src <- Seq(q(order(i)).a, q(order(i)).b)) {
    when(active(i) && src.pending) {
      assert((src.tag - head) < i.U)
      assert(!q(order(i)).executed)
    }
  }
  assert(count <= 4.U)
  assert(registers(0) === 0.U)
  assert(!issue || !wb.valid || chosen =/= head)
  assert(!execution.skippedOlder || count > 1.U)
  assert(!halted || (empty && !io.mem.valid && !wb.valid))
}

object GenerateReorder extends App {
  require(args.isEmpty || args.toList == List("zmmul"))
  _root_.circt.stage.ChiselStage.emitSystemVerilogFile(
    new RiscvOutOfOrder(args.nonEmpty),
    args = Array("--target-dir", if (args.nonEmpty) "generated/zmmul/reorder" else "generated"),
    firtoolOpts = Array("--disable-all-randomization", "--strip-debug-info",
      "--lowering-options=disallowLocalVariables,disallowPackedArrays"))
}
