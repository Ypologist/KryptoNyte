// Licensed under the Solderpad Hardware License v 2.1
package scabook.riscv

import chisel3._
import chisel3.util._

// The 128-bit round instructions in the standard Zvkned encoding.
// An LMUL=1 register holds one element group. With one group the .vs
// and .vv round keys come from the same place, but only .vv permits
// overlap. This subset does not implement the key schedule instructions.
object Cove {
  def enabled(p: Summit) = p.packing.exists(_.rounds > 0)
  def times(c: Packing) = Delta.times(c.binary16) ++ (if(c.rounds>0) Seq(2) else Seq.empty)
  def encoded(i: UInt) = {
    val id = i(19,15)
    val vv = i(31,25) === 81.U && id < 4.U
    val vs = i(31,25) === 83.U && (id < 4.U || id === 7.U) && i(11,7) =/= i(24,20)
    i(6,0) === 119.U && i(14,12) === 2.U && (vv || vs)
  }
  def group(v: VShape) = !v.wide && !v.half && !v.vl(1,0).orR && !v.start(1,0).orR

  // Public constants from NIST FIPS 197-upd1, tables 4 and 6.
  // https://doi.org/10.6028/NIST.FIPS.197-upd1
  private val forward = Seq(
    "637c777bf26b6fc53001672bfed7ab76",
    "ca82c97dfa5947f0add4a2af9ca472c0",
    "b7fd9326363ff7cc34a5e5f171d83115",
    "04c723c31896059a071280e2eb27b275",
    "09832c1a1b6e5aa0523bd6b329e32f84",
    "53d100ed20fcb15b6acbbe394a4c58cf",
    "d0efaafb434d338545f9027f503c9fa8",
    "51a3408f929d38f5bcb6da2110fff3d2",
    "cd0c13ec5f974417c4a77e3d645d1973",
    "60814fdc222a908846eeb814de5e0bdb",
    "e0323a0a4906245cc2d3ac629195e479",
    "e7c8376d8dd54ea96c56f4ea657aae08",
    "ba78252e1ca6b4c6e8dd741f4bbd8b8a",
    "703eb5664803f60e613557b986c11d9e",
    "e1f8981169d98e949b1e87e9ce5528df",
    "8ca1890dbfe6426841992d0fb054bb16"
  )
  private val inverse = Seq(
    "52096ad53036a538bf40a39e81f3d7fb",
    "7ce339829b2fff87348e4344c4dee9cb",
    "547b9432a6c2233dee4c950b42fac34e",
    "082ea16628d924b2765ba2496d8bd125",
    "72f8f66486689816d4a45ccc5d65b692",
    "6c704850fdedb9da5e154657a78d9d84",
    "90d8ab008cbcd30af7e45805b8b34506",
    "d02c1e8fca3f0f02c1afbd0301138a6b",
    "3a9111414f67dcea97f2cfcef0b4e673",
    "96ac7422e7ad3585e2f937e81c75df6e",
    "47f11a711d29c5896fb7620eaa18be1b",
    "fc563e4bc6d279209adbc0fe78cd5af4",
    "1fdda8338807c731b11210592780ec5f",
    "60517fa919b54a0d2de57a9f93c99cef",
    "a0e03b4dae2af5b0c8ebbb3c83539961",
    "172b047eba77d626e169146355210c7d"
  )
  private def bytes(table: Seq[String]) = table.flatMap(_.grouped(2).map(Integer.parseInt(_,16)))
  private val values = bytes(forward) ++ bytes(inverse)
  require(values.size==512)
  def substitutions = VecInit(values.map(_.U(8.W)))
}

// Each grant uses one shared vector issue and return slot. Stage one
// routes bytes and performs substitution. Stage two mixes each column
// and places AddRoundKey on the side required by the RISC-V encoding.
// The two clocks are independent of the data and are not timed silicon.
class CoveRound(t: Int) extends Module {
  val io = IO(new Bundle {
    val in = Input(Valid(new InletArgs(t)))
    val result = Valid(new InletAnswer(t))
  })
  val q = io.in.bits
  val inverse = !q.inst(16)
  val zero = q.inst(17)
  when(io.in.valid) { assert(Cove.encoded(q.inst) && Cove.group(q.shape)) }
  val state = q.c.asTypeOf(Vec(16,UInt(8.W)))
  val subs = Cove.substitutions
  val bytes = for(j <- 0 until 16) yield {
    val row = j%4
    val source = Mux(inverse,state((j-4*row+16)%16),state((j+4*row)%16))
    Mux(zero,state(j),subs(Cat(inverse,source)))
  }
  val permuted = RegNext(Cat(bytes.reverse))
  val key = RegNext(q.a)
  val dec = RegNext(inverse)
  val middle = !RegNext(q.inst(15))

  def xtime(x: UInt) = Cat(x(6,0),false.B) ^ Mux(x(7),27.U(8.W),0.U(8.W))
  def mix(x: Seq[UInt]) = {
    val parity = x.reduce(_ ^ _)
    x.indices.map(i => parity ^ x(i) ^ xtime(x(i) ^ x((i+1)%4)))
  }
  val input = Mux(dec,permuted ^ key,permuted)
  val columns = for(j <- 0 until 4) yield {
    val x = (0 until 4).map(k => input(32*j+8*k+7,32*j+8*k))
    val u = xtime(xtime(x(0)^x(2)))
    val v = xtime(xtime(x(1)^x(3)))
    val adjusted = x.indices.map(k => x(k) ^ Mux(dec,if(k%2==0) u else v,0.U))
    Cat(mix(adjusted).reverse)
  }
  val mixed = Mux(middle,Cat(columns.reverse),input)
  val result = Mux(dec,mixed,mixed ^ key)
  val active = RegNext(q.shape.start < q.shape.vl)
  io.result.bits.data := RegNext(Mux(active,result,RegNext(q.c)))
  io.result.bits.tag := ShiftRegister(q.tag,2)
  io.result.bits.flags := 0.U
  io.result.valid := ShiftRegister(io.in.valid,2,false.B,true.B)
}
