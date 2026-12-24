// Licensed under the Solderpad Hardware License v 2.1
package scabook.riscv

import chisel3._
import scabook.multipliers.PipelinedMultiplier

object DeepWindow {
  val config = Window(width = 4, entries = 32, deep = true)
  val d7mul = config.copy(retimed = true, drain = true, multiply = Some { (a, b, fn) =>
    val unit = Module(new PipelinedMultiplier)
    unit.io.a := a
    unit.io.b := b
    unit.io.mulOp := fn
    unit.io.result
  })
  val mul4 = config.copy(retimed = true, drain = true, laneStages = LaneMultiplier.stages,
    multiply = Some { (a, b, fn) =>
      val unit = Module(new LaneMultiplier)
      unit.io.a := a
      unit.io.b := b
      unit.io.fn := fn
      unit.io.result
    })
  // Arithmetic and bypass are identical to mul4. A guaranteed exchange
  // covers a full ROB together with the rename and delayed-release groups.
  val mulflow = mul4.copy(turnover = true, extraRegisters = 16)
  val muladd = mulflow.copy(compound = Some { (a, b, fn, addend) =>
    val unit = Module(new LaneMultiplier(withAdd = true))
    unit.io.a := a
    unit.io.b := b
    unit.io.fn := fn
    unit.io.addend.get := addend
    (unit.io.result, unit.io.sum.get)
  })
  // Match Flow32, including four spare rows of physical names.
  val flow64 = mulflow.copy(entries = 64)
  // Same compound datapath as muladd. Only the resident window grows.
  val pair64 = muladd.copy(entries = 64)
}

object GenerateDeep extends App {
  require(args.isEmpty || args.sameElements(Array("retimed")) ||
    args.sameElements(Array("drain")) || args.sameElements(Array("d7mul")) ||
    args.sameElements(Array("mul4")) || args.sameElements(Array("mulflow")) ||
    args.sameElements(Array("flow64")) ||
    args.sameElements(Array("pair64")) ||
    args.sameElements(Array("muladd")),
    "Expected no argument, retimed, drain, d7mul, mul4, mulflow, flow64, pair64 or muladd")
  val config = if (args.contains("d7mul")) DeepWindow.d7mul
    else if (args.contains("flow64")) DeepWindow.flow64
    else if (args.contains("pair64")) DeepWindow.pair64
    else if (args.contains("muladd")) DeepWindow.muladd
    else if (args.contains("mulflow")) DeepWindow.mulflow
    else if (args.contains("mul4")) DeepWindow.mul4
    else DeepWindow.config.copy(retimed = args.nonEmpty, drain = args.contains("drain"))
  val out = args.headOption.map(n => s"generated/$n").getOrElse("generated")
  _root_.circt.stage.ChiselStage.emitSystemVerilogFile(
    new RiscvSpeculative(config), args = Array("--target-dir", out),
    firtoolOpts = Array("--disable-all-randomization", "--strip-debug-info",
      "--lowering-options=disallowLocalVariables,disallowPackedArrays"))
}
