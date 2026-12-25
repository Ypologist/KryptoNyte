// Licensed under the Solderpad Hardware License v 2.1
package scabook.riscv

import chisel3._
import chisel3.util._

class Commit extends Bundle {
  val valid = Bool()
  val pc = UInt(32.W)
  val inst = UInt(32.W)
  val rd = UInt(5.W)
  val data = UInt(32.W)
  val taken = Bool()
}

class Trap extends Bundle {
  val pc = UInt(32.W)
  val cause = UInt(4.W)
  val tval = UInt(32.W)
}

class CoreIO(width: Int) extends Bundle {
  val fetchPc = Output(UInt(32.W))
  val fetch = Input(Vec(width, new FetchWord))
  val mem = new DataPort
  // Static environment selection. A byte-window scratchpad reads or writes
  // consecutive bytes beginning at any address, even across a word boundary.
  val byteWindow = Input(Bool())
  val retire = Output(Vec(width, new Commit))
  val halted = Output(Bool())
  val trap = Output(new Trap)
  val issued = Output(UInt(3.W))
  val block = Output(UInt(4.W))
}

// First reason the issue group ended. At most one reason is recorded per cycle.
object Block {
  val full :: fill :: raw :: waw :: port :: control :: loadUse :: redirect :: waitMem :: stop :: Nil = Enum(10)
}

/** Chapter 19 IF / ID / EX / MEM+WB with one architectural context.
  * The width-one comparator changes only the number of slots.
  */
class InOrder(val width: Int, val staged: Boolean = false, val zmmul: Boolean = false) extends Module {
  require(!staged || width == 1)
  require(width >= 1 && width <= 4)
  val io = IO(new CoreIO(width))
  val lanes = 0 until width
  val registers = RegInit(VecInit(Seq.fill(32)(0.U(32.W))))
  val halted = RegInit(false.B)
  val trap = RegInit(0.U.asTypeOf(new Trap))
  io.halted := halted
  io.trap := trap

  val fetchPc = RegInit("h80000000".U(32.W))
  val d = Reg(Vec(width, new FetchWord))
  val filled = RegInit(false.B)
  val x = Reg(Vec(width, new Operands))
  val xv = RegInit(VecInit(Seq.fill(width)(false.B)))
  val m = Reg(Vec(width, new Result))
  val mv = RegInit(VecInit(Seq.fill(width)(false.B)))

  // MEM/WB. Only one lane can request memory. Freeze the entire group on
  // backpressure so older writes cannot repeat while the transfer waits.
  val access = lanes.map(i => mv(i) && m(i).memory && m(i).cause === Cause.none)
  val memOp = Mux1H(access, m)
  val loadData = Access(io.mem, access.reduce(_ || _), memOp, io.byteWindow)
  val waitMem = io.mem.valid && !io.mem.ready
  val failed = lanes.map(i => mv(i) && (m(i).cause =/= Cause.none || (access(i) && io.mem.error)))
  val stop = !waitMem && failed.reduce(_ || _)
  when(stop) { halted := true.B }
  for (i <- lanes) {
    val first = !failed.take(i).foldLeft(false.B)(_ || _)
    val wb = io.retire(i)
    wb.valid := mv(i) && first && !failed(i) && !waitMem
    wb.pc := m(i).pc
    wb.inst := m(i).inst
    wb.rd := m(i).rd
    wb.data := Mux(m(i).load, loadData, m(i).data)
    wb.taken := m(i).taken
    when(wb.valid && wb.rd =/= 0.U) { registers(wb.rd) := wb.data }
    when(stop && first && failed(i)) {
      trap.pc := m(i).pc
      trap.cause := Mux(access(i), Mux(m(i).load, Cause.loadAccess, Cause.storeAccess), m(i).cause)
      // All potential payloads already cross this boundary. Select the
      // exceptional one in MEM, off the EX address/forward path.
      if (staged) {
        val r = m(i)
        trap.tval := MuxLookup(r.cause, r.data)(Seq(
          Cause.instructionMisaligned -> r.target,
          Cause.illegal -> r.inst,
          Cause.instructionAccess -> r.pc,
          Cause.breakpoint -> r.pc,
          Cause.ecall -> 0.U))
      } else { trap.tval := m(i).tval }
    }
  }
  def bypass(rs: UInt, original: UInt): UInt =
    io.retire.foldLeft(original) { (value, wb) =>
      Mux(wb.valid && wb.rd =/= 0.U && wb.rd === rs, wb.data, value)
    }

  // EX. A redirect or synchronous fault kills all younger operations. An
  // older memory fault wins even if EX is simultaneously resolving a jump.
  // In the width-one variant compare producer and consumer tags in ID.
  // An immediately dependent load cannot issue. Its later consumer still
  // uses the ordinary MEM-to-ID path, including extension and alignment.
  val forwardA = if (staged) Some(Reg(Bool())) else None
  val forwardB = if (staged) Some(Reg(Bool())) else None
  val results = lanes.map { i =>
    val op = x(i).op
    if (staged) {
      val a = Mux(forwardA.get, m(i).data, x(i).a)
      val b = Mux(forwardB.get, m(i).data, x(i).b)
      when(xv(i) && !stop && !waitMem) {
        assert(!op.useA || a === bypass(op.dec.rs1, x(i).a))
        assert(!op.useB || b === bypass(op.dec.rs2, x(i).b))
      }
      Scalar.execute(op, a, b, io.byteWindow, parallel = true, zmmul = zmmul)
    } else {
      Scalar.execute(op, bypass(op.dec.rs1, x(i).a), bypass(op.dec.rs2, x(i).b), io.byteWindow, zmmul = zmmul)
    }
  }
  val cuts = lanes.map(i => xv(i) && (results(i).taken || results(i).cause =/= Cause.none))
  val flush = cuts.reduce(_ || _)
  val target = PriorityMux(cuts, results.map(_.target))
  when(!waitMem) {
    for (i <- lanes) {
      mv(i) := xv(i) && !stop && !cuts.take(i).foldLeft(false.B)(_ || _)
      m(i) := results(i)
    }
  }

  // ID. Issue only the longest legal prefix. No lane may jump over a
  // blocked instruction. Younger writers may follow older readers (WAR).
  val packetPc = if (staged) Some(Reg(UInt(32.W))) else None
  val base = packetPc.getOrElse(fetchPc - (4 * width).U)
  val ops = lanes.map(i => Scalar.decode(base + (4 * i).U, d(i), zmmul))
  val reasons = lanes.map { i =>
    val op = ops(i)
    def older(test: Op => Bool): Bool = ops.take(i).map(test).foldLeft(false.B)(_ || _)
    val loadUse = lanes.map(j => xv(j) && x(j).op.c.memRead && x(j).op.writes &&
      op.reads(x(j).op.dec.rd)).reduce(_ || _)
    MuxCase(Block.full, Seq(
      older(o => o.control || o.cause =/= Cause.none) -> Block.control,
      older(o => o.writes && op.reads(o.dec.rd)) -> Block.raw,
      older(o => o.writes && op.writes && o.dec.rd === op.dec.rd) -> Block.waw,
      older(o => o.memory && op.memory) -> Block.port,
      loadUse -> Block.loadUse))
  }
  val enabled = filled && !flush && !stop && !halted && !waitMem
  val select = reasons.scanLeft(enabled)((ok, why) => ok && why === Block.full).tail
  val count = PopCount(select)
  io.issued := count
  io.block := MuxCase(reasons.foldRight(Block.full)((r, next) => Mux(r === Block.full, next, r)), Seq(
    (halted || stop) -> Block.stop, waitMem -> Block.waitMem,
    flush -> Block.redirect, !filled -> Block.fill))
  when(!waitMem) {
    for (i <- lanes) {
      if (staged) {
        val producer = x(i).op
        def matchTag(rs: UInt) = xv(i) && producer.writes && !producer.c.memRead && producer.dec.rd === rs
        forwardA.get := matchTag(ops(i).dec.rs1)
        forwardB.get := matchTag(ops(i).dec.rs2)
      }
      xv(i) := select(i)
      x(i).op := ops(i)
      x(i).a := bypass(ops(i).dec.rs1, registers(ops(i).dec.rs1))
      x(i).b := bypass(ops(i).dec.rs2, registers(ops(i).dec.rs2))
    }
  }

  // IF. A sliding window accepts consecutive words at any word-aligned PC.
  // Retain the unissued suffix. Fetch begins just beyond the window,
  // so a k-slot issue consumes exactly the first k fresh words.
  val window = d.toSeq ++ io.fetch.toSeq
  io.fetchPc := fetchPc
  if (staged) {
    // Never gate the payload with a late redirect. Only a real load-use
    // interlock or a blocked port must preserve a live packet.
    val fetch = !filled || reasons(0) === Block.full
    when(!waitMem && fetch) {
      d := io.fetch
      packetPc.get := fetchPc
    }
    when(!waitMem && !halted && !stop) {
      when(flush) {
        fetchPc := target
        filled := false.B
      }.elsewhen(fetch) {
        fetchPc := fetchPc + 4.U
        filled := true.B
      }
    }
  } else {
    when(!waitMem && !halted && !stop) {
      when(flush) {
        fetchPc := target
        filled := false.B
      }.elsewhen(!filled || count === width.U) {
        d := io.fetch
        fetchPc := fetchPc + (4 * width).U
        filled := true.B
      }.otherwise {
        for (k <- 1 until width) {
          when(count === k.U) {
            for (i <- lanes) { d(i) := window(i + k) }
            fetchPc := fetchPc + (4 * k).U
          }
        }
      }
    }
  }

  assert(PopCount(access) <= 1.U)
  assert(registers(0) === 0.U)
  for (i <- 1 until width) {
    assert(!io.retire(i).valid || io.retire(i - 1).valid)
  }
}

class RiscvSuperscalar2Way(mul: Boolean = false) extends InOrder(2, zmmul = mul)
class RiscvSingleIssue(mul: Boolean = false) extends InOrder(1, zmmul = mul)
class RiscvSuperscalar3Way(mul: Boolean = false) extends InOrder(3, zmmul = mul)
class RiscvSuperscalar4Way(mul: Boolean = false) extends InOrder(4, zmmul = mul)

object GenerateIssue extends App {
  require(args.length <= 1 || (args.length == 2 && args.last == "zmmul"))
  val mul = args.length == 2
  val width = args.headOption.getOrElse("2").toInt
  _root_.circt.stage.ChiselStage.emitSystemVerilogFile(
    width match {
      case 1 => new RiscvSingleIssue(mul)
      case 2 => new RiscvSuperscalar2Way(mul)
      case 3 => new RiscvSuperscalar3Way(mul)
      case 4 => new RiscvSuperscalar4Way(mul)
      case _ => throw new IllegalArgumentException("Expected a width from 1 to 4")
    },
    args = Array("--target-dir", if (mul) s"generated/zmmul/issue$width" else s"generated/$width"),
    firtoolOpts = Array("--disable-all-randomization", "--strip-debug-info", "--lowering-options=disallowLocalVariables,disallowPackedArrays"))
}

class RiscvStagedIssue(mul: Boolean = false) extends InOrder(1, staged = true, zmmul = mul)
object GenerateStaged extends App {
  require(args.isEmpty || args.toList == List("zmmul"))
  _root_.circt.stage.ChiselStage.emitSystemVerilogFile(
    new RiscvStagedIssue(args.nonEmpty),
    args = Array("--target-dir", if (args.nonEmpty) "generated/zmmul/issuestaged" else "generated/staged"),
    firtoolOpts = Array("--disable-all-randomization", "--strip-debug-info",
      "--lowering-options=disallowLocalVariables,disallowPackedArrays"))
}
