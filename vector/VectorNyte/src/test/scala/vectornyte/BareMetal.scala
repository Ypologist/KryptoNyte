// Licensed under the Solderpad Hardware License v 2.1
// See: https://solderpad.org/licenses/SHL-2.1/
package vectornyte

import java.nio.{ByteBuffer, ByteOrder}
import java.nio.file.{Files, Path, Paths}
import scala.sys.process.Process

/** Assemble the checked-in sources and copy ELF32 PT_LOAD segments, including
  * zero-filled BSS. The host never interprets the instructions.
  */
object BareMetal {
  val target: Path = Paths.get("target", "one")
  private val source = Paths.get("src", "test", "resources", "one")

  def build(name: String): Map[Long, Long] = {
    Files.createDirectories(target)
    val obj = target.resolve(s"$name.o").toString
    val elf = target.resolve(s"$name.elf")
    def run(args: String*): Unit =
      require(Process(args).! == 0, s"Failed to run ${args.mkString(" ")}")
    run(sys.env.getOrElse("CLANG", "clang"), "--target=riscv32-unknown-elf",
      "-march=rv32i_zve32x", "-mabi=ilp32", "-c", source.resolve(s"$name.S").toString, "-o", obj)
    run(sys.env.getOrElse("LD_LLD", "ld.lld"), "-m", "elf32lriscv", "--no-relax",
      "-T", source.resolve("one.ld").toString, obj, "-o", elf.toString)
    load(elf)
  }

  private def load(path: Path): Map[Long, Long] = {
    val buf = ByteBuffer.wrap(Files.readAllBytes(path)).order(ByteOrder.LITTLE_ENDIAN)
    def u16(at: Int): Int = buf.getShort(at) & 0xffff
    def u32(at: Int): Long = buf.getInt(at) & 0xffffffffL
    require(buf.getInt(0) == 0x464c457f && buf.get(4) == 1 && buf.get(5) == 1, "expected ELF32 LE")
    require(u16(16) == 2 && u16(18) == 243, "expected RISC-V executable")
    require(u32(24) == VectorNyteOne.ResetPc, "wrong entry point")
    val words = Map.newBuilder[Long, Long]
    for (i <- 0 until u16(44)) {
      val ph = buf.getInt(28) + i * u16(42)
      if (u32(ph) == 1) {
        val offset = u32(ph + 4)
        val addr = u32(ph + 12)
        val size = u32(ph + 16)
        val memSize = u32(ph + 20)
        require(u32(ph + 8) == addr && addr % 4 == 0, "expected aligned identity mapping")
        require(addr >= VectorNyteOne.ResetPc && addr + memSize <= VectorNyteOne.ResetPc + 4096)
        require(size <= memSize && offset + size <= buf.limit)
        val bytes = new Array[Byte](((memSize.toInt + 3) / 4) * 4)
        buf.position(offset.toInt)
        buf.get(bytes, 0, size.toInt)
        val segment = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        for (j <- bytes.indices by 4)
          words += (addr + j) -> (segment.getInt(j) & 0xffffffffL)
      }
    }
    val image = words.result()
    require(image.contains(VectorNyteOne.ResetPc), "missing reset instruction")
    image
  }
}
