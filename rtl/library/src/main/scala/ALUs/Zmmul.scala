// Licensed under the BSD 3-Clause License.
package ALUs

import chisel3._

/** Cache-core adapters for the public Zero/Tetra/OctoNyte multipliers.
  * These legacy cores have no illegal-instruction trap output. Suppress
  * unsupported M writes instead of treating DIV/REM as RV32I ALU ops.
  */
object Zmmul {
  def mEncoding(i: UInt): Bool = i(6, 0) === "h33".U && i(31, 25) === 1.U
  def product(i: UInt): Bool = mEncoding(i) && !i(14)

  def result(i: UInt, a: UInt, b: UInt): UInt = {
    val mul = Module(new Mul32OneCycle)
    mul.io.a := a
    mul.io.b := b
    mul.io.signedA := i(13, 12) =/= 3.U
    mul.io.signedB := !i(13)
    // Retain the full product port as in the uncached cores. Otherwise
    // hierarchical synthesis drops this duplicate output connection.
    val full = WireDefault(mul.io.product)
    dontTouch(full)
    Mux(i(13, 12).orR, mul.io.hi, mul.io.lo)
  }
}
