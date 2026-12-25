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
  val mul = args.length == 2 && args.last == "zmmul"
  require((args.length == 1 || mul) && SpecuControls.configs.contains(args.head), "Expected unified, early, combined or balanced")
  val name = args.head
  val out = if (mul) s"generated/zmmul/$name" else s"generated/$name"
  _root_.circt.stage.ChiselStage.emitSystemVerilogFile(
    new RiscvSpeculative(SpecuControls.configs(name).copy(zmmul = mul)), args = Array("--target-dir", out),
    firtoolOpts = Array("--disable-all-randomization", "--strip-debug-info",
      "--lowering-options=disallowLocalVariables,disallowPackedArrays"))
}
