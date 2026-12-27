// Licensed under the Solderpad Hardware License v 2.1
package scabook.riscv

import chisel3._
import chisel3.util._

case class Widths(fetch: Int = 8, decode: Int = 8, rename: Int = 8, dispatch: Int = 8,
                  issue: Int = 8, retire: Int = 8) {
  require(Seq(fetch, decode, rename, dispatch, issue, retire).forall(n => n >= 1 && n <= 16))
}
case class Pipes(simple: Int = 6, complex: Int = 2, branch: Int = 4, loads: Int = 4,
                 addresses: Int = 2, stores: Int = 2, floating: Int = 6) {
  require(Seq(simple, complex, branch, loads, addresses, stores, floating).forall(_ > 0))
}
case class Cache(bytes: Int, ways: Int, banks: Int, ports: Int, mshrs: Int, line: Int = 64) {
  require(Seq(line, banks).forall(isPow2(_)) && Seq(bytes, ways, ports, mshrs).forall(_ > 0))
  require(bytes % (ways * line * banks) == 0 && isPow2(bytes / ways / line / banks))
  val setsPerBank = bytes / ways / line / banks
}
// Independent cuts. Programmers see the same RV64GC instructions.
case class Stages(assist: Boolean = false, parallelPrefix: Boolean = false,
                  trainNext: Boolean = false, localPair: Boolean = false,
                  predictionEntries: Int = 0) {
  require(predictionEntries == 0 || (localPair && predictionEntries >= 2 && isPow2(predictionEntries)))
}
object Stages {
  val direct = Stages()
  val flight = Stages(assist=true, parallelPrefix=true, trainNext=true)
  val twoTargets = flight.copy(localPair=true)
}
// Dense per-instruction window. SQ capacity is separate from the load quota.
case class Packing(stores: Int = 16, second: Boolean = true, chain: Boolean = true,
                   shared: Boolean = false, fallThrough: Boolean = true, products: Int = 4,
                   delivery: Option[DeliveryPlan] = None, weave: Boolean = false,
                   disambiguate: Boolean = false, brook: Boolean = false, atlas: Boolean = false, shoal: Boolean = false, inlet: Boolean = false, lateAcc: Boolean = false,
                   basin: Boolean = false, rapids: Boolean = false,
                   horizon: Option[HorizonPlan] = None, binary16: Boolean = false, rounds: Int = 0,
                   fpTransfers: Boolean = false) {
  require(!fpTransfers || (binary16 && delivery.isDefined && atlas))
  require(rounds==0 || (binary16 && (rounds==2 || rounds==6)))
  require(!binary16 || (inlet && shoal))
  require(isPow2(stores) && stores >= 4)
}
case class Summit(width: Widths = Widths(), rob: Int = 320, prf: Int = 416, iq: Int = 128,
                  lsq: Int = 96, threads: Int = 1, pipes: Pipes = Pipes(),
                  l1i: Cache = Cache(65536, 4, 4, 1, 8),
                  l1d: Cache = Cache(98304, 6, 8, 1, 16),
                  l2: Cache = Cache(2097152, 8, 8, 1, 32),
                  iTlb: Int = 16, dTlb: Int = 16, history: Int = 256, checkpoints: Int = 16, blocks: Int = 4, fastFp: Boolean = false,
                  stages: Stages = Stages.direct, protectedMemory: Boolean = false,
                  packing: Option[Packing] = None,
                  lookaside: Option[Lookaside] = None) {
  require(threads == 1 || threads == 2)
  require(Seq(rob, prf, iq, lsq).forall(n => n > 0 && n % threads == 0))
  require(Seq(iTlb, dTlb, history).forall(isPow2(_)) && checkpoints > 0 && blocks > 0)
  require(prf >= threads * 32 + width.rename && rob >= width.retire.max(width.dispatch))
  val perHart = rob / threads
  val sv48 = lookaside.exists(_.sv48)
  require(!sv48 || protectedMemory)
}
object Summit {
  def scale(n: Int, harts: Int = 1): Summit =
    Summit(rob = n, prf = n + 96, threads = harts)
  val bringup = Summit(Widths(1,1,1,1,1,1), rob = 16, prf = 48, iq = 8, lsq = 8,
    pipes = Pipes(1,1,1,1,1,1,1), iTlb = 8, dTlb = 8)
  val eight = scale(320)
  val spatial = scale(320, 2)
  val six = eight.copy(fastFp=true)
  val flight = six.copy(stages=Stages.flight)
  val paired = flight.copy(stages=Stages.twoTargets)
  val splitScan = paired.copy(stages=Stages.twoTargets.copy(predictionEntries=64))
  val guarded = flight.copy(protectedMemory=true)
  def packed(w: Int, n: Int, stores: Int): Summit = {
    require(w == 4 || w == 8)
    val units = if(w == 4) Pipes(2,2,4,2,2,2,3) else Pipes()
    val ports = Widths(w,w,w,w,w,w)
    paired.copy(width=ports,rob=n,prf=n+64,iq=n,lsq=n/2+stores,
      history=512,checkpoints=n,protectedMemory=true,pipes=units,
      l1d=paired.l1d.copy(ports=2),packing=Some(Packing(stores)))
  }
  val crest4 = packed(4,64,16)
  val crest8 = packed(8,128,32)
  val terrace8 = crest8.copy(lookaside=Some(Lookaside()))
  // Vary decode and retirement without changing the core's cache and
  // per-context capacity. Six simple and two complex paths may all add.
  def reach(w: Int, n: Int = 128, stores: Int = 32, loads: Int = 64): Summit = {
    require((w == 8 || w == 10) && n >= 2*w && n <= 256)
    terrace8.copy(width=Widths(16,w,w,w,w,w),rob=n,iq=n,prf=n+64,
      checkpoints=n,lsq=loads+stores,packing=Some(Packing(stores,delivery=Some(DeliveryPlan()))))
  }
  val weave10 = {
    val base = reach(10)
    base.copy(packing=Some(base.packing.get.copy(weave=true)))
  }
  val brook10 = weave10.copy(packing=Some(weave10.packing.get.copy(disambiguate=true,brook=true)))
  val tide10 = weave10.copy(packing=Some(weave10.packing.get.copy(disambiguate=true)))
  val atlas10 = brook10.copy(lookaside=Some(Lookaside(sv48=true)),
    packing=Some(brook10.packing.get.copy(atlas=true)))
  val shoal10 = atlas10.copy(packing=Some(atlas10.packing.get.copy(shoal=true)))
  val inlet10 = shoal10.copy(prf=shoal10.rob+96,packing=Some(shoal10.packing.get.copy(inlet=true)))
  val estuary10 = inlet10.copy(packing=Some(inlet10.packing.get.copy(lateAcc=true)))
  // Two contexts each have a separate ring. Only admission is reduced
  // during sensitivity runs. A smaller live budget is not a smaller die.
  val basin10 = estuary10.copy(rob=160,iq=160,checkpoints=160,prf=256,lsq=160,
    packing=Some(estuary10.packing.get.copy(stores=64,basin=true)))
  def rapids(products: Int): Summit = {
    require(products == 2 || products == 4)
    basin10.copy(packing=Some(basin10.packing.get.copy(rapids=true,products=products)))
  }
  val horizon10 = {
    val base = rapids(4)
    base.copy(packing=Some(base.packing.get.copy(horizon=Some(HorizonPlan()))))
  }
  val delta10 = horizon10.copy(packing=Some(horizon10.packing.get.copy(binary16=true)))
  def cove10(n: Int) = delta10.copy(packing=Some(delta10.packing.get.copy(rounds=n)))
  // Preserve Cove10 as the four-product alternative. Only the integer
  // launch and return budget changes. The two dividers already arbitrate
  // with these same launches. A 128-bit group occupies one shared FP slot.
  val harbor10 = {
    val base = cove10(2)
    base.copy(packing=Some(base.packing.get.copy(products=base.pipes.complex)))
  }
  // Use the same four read and two write resources for floating-point data.
  val fjord10 = harbor10.copy(packing=Some(harbor10.packing.get.copy(fpTransfers=true)))
  val terrace4 = crest4.copy(lookaside=Some(Lookaside()))
  val terraceHart = bringup.copy(protectedMemory=true, lookaside=Some(Lookaside()))
  val terrace48Hart = terraceHart.copy(lookaside=Some(Lookaside(sv48=true)))
  // Same aggregate window and ports, two architectural namespaces.
  val crestTwin = crest8.copy(threads=2,prf=2*(64+64),
    packing=Some(Packing(stores=16,shared=true)))
  def twoReads(base: Summit): Summit = base.copy(l1d=base.l1d.copy(ports=2))
  val fourBanks = eight.copy(l1d=eight.l1d.copy(banks=4),l2=eight.l2.copy(banks=4))
  val oneRecord = eight.copy(l2=eight.l2.copy(mshrs=8))
  val guardedTwin = spatial.copy(fastFp=true,stages=Stages.flight,protectedMemory=true)
}

// Increment is bounded by the ring size. Use a carry bit even for a
// power-of-two depth and never permit the unused binary pointer codes.
object Ring {
  def add(ptr: UInt, amount: UInt, size: Int): UInt = {
    val sum = ptr +& amount
    Mux(sum >= size.U, sum - size.U, sum)(log2Ceil(size)-1,0)
  }
  def distance(first: UInt, last: UInt, size: Int): UInt =
    Mux(last >= first, last - first, (size.U +& last) - first)(log2Ceil(size)-1,0)
}

class Retirement extends Bundle {
  val valid = Bool()
  val pc = UInt(64.W)
  val insn = UInt(32.W)
  val rd = UInt(5.W)
  val fp = Bool()
  val data = UInt(64.W)
  val flags = UInt(5.W)
  val mode = UInt(2.W)
}
class Trap extends Bundle {
  val valid = Bool()
  val pc = UInt(64.W)
  val cause = UInt(64.W)
  val tval = UInt(64.W)
}
