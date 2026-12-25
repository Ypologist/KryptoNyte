// Licensed under the Solderpad Hardware License v 2.1
package scabook.riscv

import org.scalatest.flatspec.AnyFlatSpec

class Stride64Spec extends WindowChecks(DeepWindow.stride64)
class Stride64CapacitySpec extends WindowCapacityChecks(DeepWindow.stride64)
class Stride64ProductSpec extends ProductPrecisionChecks(DeepWindow.stride64)
class Stride64RowSpec extends ProductRowPrecisionChecks(DeepWindow.stride64)
class Stride64PrivateSpec extends PrivateChecks(DeepWindow.stride64)

class Stride64SettingsSpec extends AnyFlatSpec {
  it should "retain the cumulative controls inherited from pulse64" in {
    assert(DeepWindow.stride64 == DeepWindow.pulse64.copy(responseWake = true))
  }
}
