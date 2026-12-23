// Licensed under the Solderpad Hardware License v 2.1
package scabook.riscv

object DeepWindow {
  val config = Window(width = 4, entries = 32, deep = true)
}

object GenerateDeep extends App {
  _root_.circt.stage.ChiselStage.emitSystemVerilogFile(
    new RiscvSpeculative(DeepWindow.config), args = Array("--target-dir", "generated"),
    firtoolOpts = Array("--disable-all-randomization", "--strip-debug-info",
      "--lowering-options=disallowLocalVariables,disallowPackedArrays"))
}
