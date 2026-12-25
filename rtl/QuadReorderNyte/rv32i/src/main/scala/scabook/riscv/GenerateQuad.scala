// Licensed under the Solderpad Hardware License v 2.1
package scabook.riscv

/** One control at the same ROB capacity as the default four-wide design. */
object QuadWindows {
  val pair32 = Window(width = 2, entries = 32)
  val quad32 = Window(width = 4, entries = 32)
  val quad64 = Window(width = 4, entries = 64)
  val configs = Map("pair32" -> pair32, "quad32" -> quad32, "quad64" -> quad64)
}

object GenerateQuad extends App {
  val mul = args.length == 2 && args.last == "zmmul"
  require((args.length == 1 || mul) && QuadWindows.configs.contains(args.head), "Expected pair32, quad32 or quad64")
  val name = args.head
  val out = if (mul) s"generated/zmmul/$name" else s"generated/$name"
  _root_.circt.stage.ChiselStage.emitSystemVerilogFile(
    new RiscvSpeculative(QuadWindows.configs(name).copy(zmmul = mul)), args = Array("--target-dir", out),
    firtoolOpts = Array("--disable-all-randomization", "--strip-debug-info",
      "--lowering-options=disallowLocalVariables,disallowPackedArrays"))
}
