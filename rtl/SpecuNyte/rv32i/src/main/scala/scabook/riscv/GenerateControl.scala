// Licensed under the Solderpad Hardware License v 2.1
package scabook.riscv

object SpecuControls {
  val configs = Map(
    "unified" -> Window(unified = true),
    "early" -> Window(early = true),
    "combined" -> Window(unified = true, early = true),
    "balanced" -> Window(unified = true, early = true, balanced = true))
}

object GenerateControl extends App {
  require(args.length == 1 && SpecuControls.configs.contains(args.head), "Expected unified, early, combined or balanced")
  val name = args.head
  _root_.circt.stage.ChiselStage.emitSystemVerilogFile(
    new RiscvSpeculative(SpecuControls.configs(name)), args = Array("--target-dir", s"generated/$name"),
    firtoolOpts = Array("--disable-all-randomization", "--strip-debug-info",
      "--lowering-options=disallowLocalVariables,disallowPackedArrays"))
}
