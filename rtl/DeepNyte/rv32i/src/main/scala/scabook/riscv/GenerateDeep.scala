// Licensed under the Solderpad Hardware License v 2.1
package scabook.riscv

object DeepWindow {
  val config = Window(width = 4, entries = 32, deep = true)
}

object GenerateDeep extends App {
  require(args.isEmpty || args.sameElements(Array("retimed")), "Expected no argument or retimed")
  val config = DeepWindow.config.copy(retimed = args.nonEmpty)
  val out = if (config.retimed) "generated/retimed" else "generated"
  _root_.circt.stage.ChiselStage.emitSystemVerilogFile(
    new RiscvSpeculative(config), args = Array("--target-dir", out),
    firtoolOpts = Array("--disable-all-randomization", "--strip-debug-info",
      "--lowering-options=disallowLocalVariables,disallowPackedArrays"))
}
