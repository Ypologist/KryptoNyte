// Licensed under the Solderpad Hardware License v 2.1
package scabook.riscv

object DeepWindow {
  val config = Window(width = 4, entries = 32, deep = true)
}

object GenerateDeep extends App {
  require(args.isEmpty || args.sameElements(Array("retimed")) ||
    args.sameElements(Array("drain")) || args.sameElements(Array("fusion")),
    "Expected no argument, retimed, drain or fusion")
  val config = DeepWindow.config.copy(retimed = args.nonEmpty,
    drain = args.contains("drain") || args.contains("fusion"), fusion = args.contains("fusion"))
  val out = args.headOption.map(n => s"generated/$n").getOrElse("generated")
  _root_.circt.stage.ChiselStage.emitSystemVerilogFile(
    new RiscvSpeculative(config), args = Array("--target-dir", out),
    firtoolOpts = Array("--disable-all-randomization", "--strip-debug-info",
      "--lowering-options=disallowLocalVariables,disallowPackedArrays"))
}
