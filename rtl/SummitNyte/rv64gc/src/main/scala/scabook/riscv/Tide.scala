// Licensed under the Solderpad Hardware License v 2.1
package scabook.riscv

import chisel3._

// A disjointness guess is about addresses, not values or producer names.
// A load may pass an unresolved store iff *no known bytes* overlap.
// Only a completed, successful speculative RAM read leaves a bit here.
// It creates a compulsory read at retirement, using a real memory port.
// No data port is added. The check may take arbitrarily many retries.
class Tide(n: Int,w: Int) {
  val owed = RegInit(0.U(n.W))
  val trial = Wire(Vec(w,Bool()))
  val mismatch = Wire(Vec(w,Bool()))
}
class TideCount extends Bundle {
  val unknown = UInt(4.W)
  val eligible = UInt(4.W)
  val started = UInt(4.W)
  val probes = UInt(4.W)
  val clean = UInt(4.W)
  val changed = UInt(4.W)
  val faults = UInt(4.W)
  val waiting = UInt(10.W)
}
