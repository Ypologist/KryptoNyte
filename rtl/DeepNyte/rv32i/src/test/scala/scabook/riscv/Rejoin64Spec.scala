// Licensed under the Solderpad Hardware License v 2.1
package scabook.riscv

import org.scalatest.flatspec.AnyFlatSpec

class Rejoin64RecoverySpec extends RecoveryChecks(DeepWindow.rejoin64)
class Rejoin64Spec extends WindowChecks(DeepWindow.rejoin64)
class Rejoin64CapacitySpec extends WindowCapacityChecks(DeepWindow.rejoin64)
class Rejoin64ProductSpec extends ProductPrecisionChecks(DeepWindow.rejoin64)
class Rejoin64RowSpec extends ProductRowPrecisionChecks(DeepWindow.rejoin64)
class Rejoin64PrivateSpec extends PrivateChecks(DeepWindow.rejoin64)

class Rejoin64SettingsSpec extends AnyFlatSpec {
  it should "retain the cumulative controls inherited from spark64" in {
    assert(DeepWindow.rejoin64 == DeepWindow.spark64.copy(checkpoint = true, stagedCut = true))
  }
}
