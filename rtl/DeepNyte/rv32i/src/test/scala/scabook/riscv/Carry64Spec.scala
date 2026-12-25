// Licensed under the Solderpad Hardware License v 2.1
package scabook.riscv

import org.scalatest.flatspec.AnyFlatSpec

class Carry64Spec extends WindowChecks(DeepWindow.carry64)
class Carry64CapacitySpec extends WindowCapacityChecks(DeepWindow.carry64)
class Carry64ProductSpec extends ProductPrecisionChecks(DeepWindow.carry64)
class Carry64RowSpec extends ProductRowPrecisionChecks(DeepWindow.carry64)
class Carry64PrivateSpec extends PrivateChecks(DeepWindow.carry64)

class Carry64SettingsSpec extends AnyFlatSpec {
  it should "extend both control and product lineages without shrinking the window" in {
    val p = DeepWindow.carry64
    assert(p == DeepWindow.pfinish.copy(entries = 64))
    assert(p.width == 4 && p.entries == 64 && p.rows == 16 && p.phys == 112)
    assert(p.slotBits == 6 && p.tagBits == 7 && p.extraRegisters == 16)
    assert(p.deep && p.retimed && p.drain && p.stream && p.turnover)
    assert(p.localProducts && p.laneStages == 4 && p.sharedProduct.isEmpty)
    assert(p.stackOnly && p.returnDepth == 8 && p.steer)
    assert(p.relay && p.tagMatch && p.fastInteger)
    assert(p.privateLoads && p.storeLookup && p.paceLoads && p.loadPorts == 2)
    assert(p.storeDepth == 8 && p.splitStores && p.balanceStores && p.finishStores)
  }
}

class Launch64Spec extends WindowChecks(DeepWindow.launch64)
class Launch64CapacitySpec extends WindowCapacityChecks(DeepWindow.launch64)
class Launch64ProductSpec extends ProductPrecisionChecks(DeepWindow.launch64)
class Launch64RowSpec extends ProductRowPrecisionChecks(DeepWindow.launch64)
class Launch64PrivateSpec extends PrivateChecks(DeepWindow.launch64)

class Pulse64Spec extends WindowChecks(DeepWindow.pulse64)
class Pulse64CapacitySpec extends WindowCapacityChecks(DeepWindow.pulse64)
class Pulse64ProductSpec extends ProductPrecisionChecks(DeepWindow.pulse64)
class Pulse64RowSpec extends ProductRowPrecisionChecks(DeepWindow.pulse64)
class Pulse64PrivateSpec extends PrivateChecks(DeepWindow.pulse64)

class Pulse64SettingsSpec extends AnyFlatSpec {
  it should "extend only the short result broadcast on the cumulative configuration" in {
    assert(DeepWindow.pulse64 == DeepWindow.carry64.copy(holdPulse = true))
    assert(DeepWindow.launch64 == DeepWindow.carry64.copy(dispatchReady = true))
  }
}
