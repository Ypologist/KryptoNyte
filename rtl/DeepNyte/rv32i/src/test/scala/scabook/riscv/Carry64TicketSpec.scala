// Licensed under the Solderpad Hardware License v 2.1
package scabook.riscv

import chisel3._
import chisel3.util.Cat
import chisel3.simulator.EphemeralSimulator._
import org.scalatest.flatspec.AnyFlatSpec

/** Exercise the real eight-entry store queue with a seven-bit ticket ring. */
private[riscv] class Carry64TicketProbe extends Module {
  val head = IO(Input(UInt(7.W)))
  val ticket = IO(Input(UInt(7.W)))
  val widthCode = IO(Input(UInt(2.W)))
  val address = IO(Input(UInt(32.W)))
  val payload = IO(Input(UInt(32.W)))
  val fields = IO(Input(UInt(2.W)))
  val reserve = IO(Input(Bool()))
  val commit = IO(Input(Bool()))
  val launch = IO(Input(Bool()))
  val decision = IO(Output(UInt(2.W))) // cover, disjoint pass
  val value = IO(Output(UInt(32.W)))
  val count = IO(Output(UInt(4.W)))

  val p = DeepWindow.carry64
  val queue = new PendingStores(p, head)
  queue.reserve(ticket, widthCode, reserve)
  queue.collect(ticket, address, payload, fields)
  queue.release(commit, false.B)
  count := queue.occupancy

  val addr = RegNext(address)
  val size = RegNext(widthCode)
  val (disjoint, cover, raw) = queue.lookup(RegNext(ticket), addr, size,
    RegNext(launch, false.B), Some(ticket), x => x,
    Some(queue.lanesFor(address, widthCode)))
  decision := Cat(cover, disjoint)
  value := raw
}

class Carry64TicketSpec extends AnyFlatSpec {
  it should "keep ticket wrap, unknown fields and partial aliases ordered at 64 entries" in {
    simulate(new Carry64TicketProbe) { d =>
      val ram = 0x80000200L
      d.head.poke(127.U)
      d.ticket.poke(127.U)
      d.widthCode.poke(2.U)
      d.address.poke(ram.U)
      d.payload.poke(0x11223344L.U)
      d.fields.poke(0.U)
      d.reserve.poke(false.B)
      d.commit.poke(false.B)
      d.launch.poke(false.B)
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
      def supply(t: Int, parts: Int, addr: Long, data: Long): Unit = {
        d.ticket.poke(t.U)
        d.fields.poke(parts.U)
        d.address.poke(addr.U)
        d.payload.poke(data.U)
        d.clock.step()
        d.fields.poke(0.U)
      }
      def lookup(load: Int, addr: Long, size: Int): Unit = {
        d.ticket.poke(load.U)
        d.address.poke(addr.U)
        d.widthCode.poke(size.U)
        d.launch.poke(true.B)
        d.clock.step()
        d.launch.poke(false.B)
      }

      // The older full word is ticket 127. Ticket zero is its younger alias.
      allocate(127, 2)
      supply(127, 3, ram, 0x11223344L)
      allocate(0, 0)
      d.count.expect(2.U)

      // Unknown address on the wrapped younger ticket blocks a decision.
      lookup(1, ram, 2)
      d.decision.expect(0.U)

      // Once its address is known, missing data blocks forwarding of the
      // exact byte. Supplying data resolves that byte, while the same younger
      // partial store still vetoes a full-word load beside ticket 127.
      supply(0, 1, ram + 1, 0)
      lookup(1, ram + 1, 0)
      d.decision.expect(0.U)
      supply(0, 2, 0, 0x000000aaL)
      lookup(1, ram + 1, 0)
      d.decision.expect(2.U)
      d.clock.step() // Pfinish selects the registered winner in WB.
      d.value.expect(0xaa.U)
      lookup(1, ram, 2)
      d.decision.expect(0.U)

      // A disjoint load is safe even though an older store's payload need not
      // participate in forwarding. The ticket interval still crosses 127 to 0.
      lookup(1, ram + 4, 2)
      d.decision.expect(1.U)

      // Releasing ticket 127 advances the circular head without reclaiming
      // ticket zero early. A load after it still sees the wrapped partial store.
      d.commit.poke(true.B)
      d.clock.step()
      d.commit.poke(false.B)
      d.head.poke(0.U)
      d.count.expect(1.U)
      lookup(1, ram, 2)
      d.decision.expect(0.U)
    }
  }
}
