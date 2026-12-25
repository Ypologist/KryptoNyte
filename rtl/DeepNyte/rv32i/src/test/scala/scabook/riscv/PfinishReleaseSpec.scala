// Licensed under the Solderpad Hardware License v 2.1
package scabook.riscv

import chisel3._
import chisel3.simulator.EphemeralSimulator._
import org.scalatest.flatspec.AnyFlatSpec

/** Launch EX1, compare at EX2, consume the saved word at WB. */
private[riscv] class FinishProbe extends Module {
  val head = IO(Input(UInt(6.W)))
  val store = IO(Input(UInt(6.W)))
  val load = IO(Input(UInt(6.W)))
  val reserve = IO(Input(Bool()))
  val collect = IO(Input(Bool()))
  val launch = IO(Input(Bool()))
  val releaseHead = IO(Input(Bool()))
  val word = IO(Input(UInt(32.W)))
  val hit = IO(Output(Bool()))
  val value = IO(Output(UInt(32.W)))
  val count = IO(Output(UInt(4.W)))
  val queue = new PendingStores(DeepWindow.pfinish, head)
  val addr = 0x80000200L.U(32.W)
  val size = 2.U(2.W)
  queue.reserve(store, size, reserve)
  queue.collect(store, addr, word, Mux(collect, 3.U, 0.U))
  queue.release(releaseHead, false.B)
  count := queue.occupancy
  val (_, matched, saved) = queue.lookup(RegNext(load), addr, size,
    RegNext(launch, false.B), Some(load), x => x, Some(queue.lanesFor(addr, size)))
  hit := matched
  value := saved
}

class PfinishReleaseSpec extends AnyFlatSpec {
  it should "sample an EX2 winner before release and exclude an EX1 release after wrap" in {
    simulate(new FinishProbe) { d =>
      d.head.poke(63.U)
      d.store.poke(63.U)
      d.load.poke(0.U) // the load follows ticket 63
      d.reserve.poke(false.B)
      d.collect.poke(false.B)
      d.launch.poke(false.B)
      d.releaseHead.poke(false.B)
      d.word.poke(0x89abcdefL.U)
      d.reset.poke(true.B)
      d.clock.step(2)
      d.reset.poke(false.B)
      def insert(): Unit = {
        d.reserve.poke(true.B)
        d.clock.step()
        d.reserve.poke(false.B)
        d.collect.poke(true.B)
        d.clock.step()
        d.collect.poke(false.B)
      }
      insert()
      d.launch.poke(true.B)
      d.clock.step()
      d.launch.poke(false.B)
      d.releaseHead.poke(true.B)
      d.hit.expect(true.B) // release on EX2 still participates
      d.clock.step()
      d.head.poke(0.U)
      d.store.poke(0.U)
      d.releaseHead.poke(false.B)
      d.word.poke(0x12345678L.U)
      d.count.expect(0.U)
      d.value.expect(0x89abcdefL.U) // WB belongs to the retired store
      insert()
      d.load.poke(1.U)
      d.launch.poke(true.B)
      d.releaseHead.poke(true.B) // release at launch, already in memory at EX2
      d.clock.step()
      d.head.poke(1.U)
      d.launch.poke(false.B)
      d.releaseHead.poke(false.B)
      d.count.expect(0.U)
      d.hit.expect(false.B)
    }
  }
}
