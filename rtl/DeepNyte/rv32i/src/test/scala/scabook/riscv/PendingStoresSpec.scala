// Licensed under the Solderpad Hardware License v 2.1
package scabook.riscv

import chisel3._
import chisel3.simulator.EphemeralSimulator._
import org.scalatest.flatspec.AnyFlatSpec

/** Drive the same queue that handles both Ptwin ports, including a wrap
  * of the physical ring and the six-bit store sequence number.
  */
private[riscv] class QueueProbe extends Module {
  val head = IO(Input(UInt(6.W)))
  val ticket = IO(Input(UInt(6.W)))
  val widthCode = IO(Input(UInt(2.W)))
  val fields = IO(Input(UInt(2.W)))
  val address = IO(Input(UInt(32.W)))
  val payload = IO(Input(UInt(32.W)))
  val reserve = IO(Input(Bool()))
  val cleanup = IO(Input(Bool()))
  val count = IO(Output(UInt(4.W)))
  val decision = IO(Output(UInt(2.W)))
  val data = IO(Output(UInt(32.W)))
  val queue = new PendingStores(DeepWindow.ptwin, head)
  queue.reserve(ticket, widthCode, reserve)
  queue.collect(ticket, address, payload, fields)
  queue.release(false.B, cleanup)
  count := queue.occupancy
  val (pass, hit, raw) = queue.lookup(ticket, address, widthCode, !reserve && !fields.orR)
  decision := chisel3.util.Cat(hit, pass)
  data := raw
}

class PendingStoresSpec extends AnyFlatSpec {
  it should "ignore younger stores, select the last older byte and clear partial updates" in {
    simulate(new QueueProbe) { d =>
      val ram = 0x80000200L
      d.head.poke(62.U)
      d.address.poke(ram.U)
      d.payload.poke(0.U)
      d.ticket.poke(62.U)
      d.widthCode.poke(2.U)
      d.fields.poke(0.U)
      d.reserve.poke(false.B)
      d.cleanup.poke(false.B)
      d.reset.poke(true.B)
      d.clock.step(2)
      d.reset.poke(false.B)
      def allocate(t: Int, size: Int): Unit = {
        d.ticket.poke(t.U)
        d.widthCode.poke(size.U)
        d.fields.poke(0.U)
        d.reserve.poke(true.B)
        d.clock.step()
        d.reserve.poke(false.B)
      }
      def supply(t: Int, part: Int, addr: Long, data: Long): Unit = {
        d.ticket.poke(t.U)
        d.fields.poke(part.U)
        d.address.poke(addr.U)
        d.payload.poke(data.U)
        d.clock.step()
        d.fields.poke(0.U)
      }
      def check(t: Int, addr: Long, size: Int, result: Int, data: Long = 0L): Unit = {
        d.ticket.poke(t.U)
        d.address.poke(addr.U)
        d.widthCode.poke(size.U)
        d.decision.expect(result.U)
        if (result == 2) d.data.expect(data.U)
      }
      allocate(62,2)
      allocate(63,2)
      allocate(0,2)
      allocate(1,0)
      d.count.expect(4.U)
      supply(62,3,ram,11)
      supply(63,3,ram,22)
      supply(0,2,0,33)               // data before address
      check(0,ram,2,2,22)           // slot zero is younger
      check(1,ram,2,0)              // unknown older address
      supply(0,1,ram,0)
      check(1,ram,2,2,33)           // slot zero supersedes seven
      supply(1,1,ram+1,0)           // address before data
      check(2,ram+4,2,1)            // no alias, datum unnecessary
      check(2,ram+1,0,0)
      supply(1,2,0,170)
      check(2,ram+1,0,2,170)
      check(2,ram,2,0)              // partial hit vetoes both older words
      allocate(2,2)
      supply(2,1,ram+4,0)
      d.cleanup.poke(true.B)
      d.clock.step()
      d.count.expect(0.U)
      d.cleanup.poke(false.B)
      d.head.poke(2.U)
      allocate(2,2)
      supply(2,2,0,77)
      check(3,ram+4,2,0)            // no stale address after squash
      supply(2,1,ram+4,0)
      check(3,ram+4,2,2,77)
    }
  }
}
