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

class Splice64Spec extends WindowChecks(DeepWindow.splice64)
class Splice64CapacitySpec extends WindowCapacityChecks(DeepWindow.splice64)
class Splice64ProductSpec extends ProductPrecisionChecks(DeepWindow.splice64)
class Splice64RowSpec extends ProductRowPrecisionChecks(DeepWindow.splice64)
class Splice64PrivateSpec extends PrivateChecks(DeepWindow.splice64)

class Splice64SettingsSpec extends AnyFlatSpec {
  it should "retain the cumulative controls inherited from spark64" in {
    assert(DeepWindow.splice64 == DeepWindow.spark64.copy(splice = true))
  }
}

class Weave64Spec extends WindowChecks(DeepWindow.weave64)
class Weave64CapacitySpec extends WindowCapacityChecks(DeepWindow.weave64)
class Weave64ProductSpec extends ProductPrecisionChecks(DeepWindow.weave64)
class Weave64RowSpec extends ProductRowPrecisionChecks(DeepWindow.weave64)
class Weave64PrivateSpec extends PrivateChecks(DeepWindow.weave64)

class Weave64SettingsSpec extends AnyFlatSpec {
  it should "retain the cumulative controls inherited from rejoin64" in {
    assert(DeepWindow.weave64 == DeepWindow.rejoin64.copy(splice = true))
  }
}

class Weave64RecoverySpec extends RecoveryChecks(DeepWindow.weave64)
class Weave64PrecisionSpec extends AcrossChecks(DeepWindow.weave64)

class Chain64Spec extends WindowChecks(DeepWindow.chain64)
class Chain64CapacitySpec extends WindowCapacityChecks(DeepWindow.chain64)
class Chain64ProductSpec extends ProductPrecisionChecks(DeepWindow.chain64)
class Chain64RowSpec extends ProductRowPrecisionChecks(DeepWindow.chain64)
class Chain64PrivateSpec extends PrivateChecks(DeepWindow.chain64)

class Chain64SettingsSpec extends AnyFlatSpec {
  it should "retain the cumulative controls inherited from weave64" in {
    assert(DeepWindow.chain64 == DeepWindow.weave64.copy(leadInteger = true))
  }
}

class Chain64RecoverySpec extends RecoveryChecks(DeepWindow.chain64)
class Chain64PrecisionSpec extends AcrossChecks(DeepWindow.chain64)

class Reach64Spec extends WindowChecks(DeepWindow.reach64)
class Reach64CapacitySpec extends WindowCapacityChecks(DeepWindow.reach64)
class Reach64ProductSpec extends ProductPrecisionChecks(DeepWindow.reach64)
class Reach64RowSpec extends ProductRowPrecisionChecks(DeepWindow.reach64)
class Reach64PrivateSpec extends PrivateChecks(DeepWindow.reach64)

class Reach64SettingsSpec extends AnyFlatSpec {
  it should "retain the cumulative controls inherited from weave64" in {
    assert(DeepWindow.reach64 == DeepWindow.weave64.copy(resumeSuffix = true, serviceTurn = true))
  }
}

class Reach64RecoverySpec extends RecoveryChecks(DeepWindow.reach64)
class Reach64PrecisionSpec extends AcrossChecks(DeepWindow.reach64)

class Bridge64Spec extends WindowChecks(DeepWindow.bridge64)
class Bridge64CapacitySpec extends WindowCapacityChecks(DeepWindow.bridge64)
class Bridge64ProductSpec extends ProductPrecisionChecks(DeepWindow.bridge64)
class Bridge64RowSpec extends ProductRowPrecisionChecks(DeepWindow.bridge64)
class Bridge64PrivateSpec extends PrivateChecks(DeepWindow.bridge64)

class Bridge64SettingsSpec extends AnyFlatSpec {
  it should "retain the cumulative controls inherited from reach64" in {
    assert(DeepWindow.bridge64 == DeepWindow.reach64.copy(targetFetch = true))
  }
}

class Bridge64RecoverySpec extends RecoveryChecks(DeepWindow.bridge64)
class Bridge64PrecisionSpec extends AcrossChecks(DeepWindow.bridge64)

class Shelter64Spec extends WindowChecks(DeepWindow.shelter64)
class Shelter64CapacitySpec extends WindowCapacityChecks(DeepWindow.shelter64)
class Shelter64ProductSpec extends ProductPrecisionChecks(DeepWindow.shelter64)
class Shelter64RowSpec extends ProductRowPrecisionChecks(DeepWindow.shelter64)
class Shelter64PrivateSpec extends PrivateChecks(DeepWindow.shelter64)

class Shelter64SettingsSpec extends AnyFlatSpec {
  it should "retain the cumulative controls inherited from bridge64" in {
    assert(DeepWindow.shelter64 == DeepWindow.bridge64.copy(spareRead = true))
  }
}

class Shelter64RecoverySpec extends RecoveryChecks(DeepWindow.shelter64)
class Shelter64PrecisionSpec extends AcrossChecks(DeepWindow.shelter64)

class Pivot64Spec extends WindowChecks(DeepWindow.pivot64)
class Pivot64CapacitySpec extends WindowCapacityChecks(DeepWindow.pivot64)
class Pivot64ProductSpec extends ProductPrecisionChecks(DeepWindow.pivot64)
class Pivot64RowSpec extends ProductRowPrecisionChecks(DeepWindow.pivot64)
class Pivot64PrivateSpec extends PrivateChecks(DeepWindow.pivot64)

class Pivot64SettingsSpec extends AnyFlatSpec {
  it should "retain the cumulative controls inherited from shelter64" in {
    assert(DeepWindow.pivot64 == DeepWindow.shelter64.copy(prepareTurn = true))
  }
}

class Pivot64RecoverySpec extends RecoveryChecks(DeepWindow.pivot64)
class Pivot64PrecisionSpec extends AcrossChecks(DeepWindow.pivot64)
