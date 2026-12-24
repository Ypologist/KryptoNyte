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
}

object GenerateDeep extends App {
  require(args.isEmpty || args.sameElements(Array("retimed")) ||
    args.sameElements(Array("drain")) || args.sameElements(Array("d7mul")) ||
    args.sameElements(Array("mul4")),
    "Expected no argument, retimed, drain, d7mul or mul4")
  val config = if (args.contains("d7mul")) DeepWindow.d7mul
    else if (args.contains("mul4")) DeepWindow.mul4
    else DeepWindow.config.copy(retimed = args.nonEmpty, drain = args.contains("drain"))
  val out = args.headOption.map(n => s"generated/$n").getOrElse("generated")
  _root_.circt.stage.ChiselStage.emitSystemVerilogFile(
    new RiscvSpeculative(config), args = Array("--target-dir", out),
    firtoolOpts = Array("--disable-all-randomization", "--strip-debug-info",
      "--lowering-options=disallowLocalVariables,disallowPackedArrays"))
}
