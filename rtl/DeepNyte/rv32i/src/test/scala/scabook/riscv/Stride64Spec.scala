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

class Jet64Spec extends WindowChecks(DeepWindow.jet64)
class Jet64CapacitySpec extends WindowCapacityChecks(DeepWindow.jet64)
class Jet64ProductSpec extends ProductPrecisionChecks(DeepWindow.jet64)
class Jet64RowSpec extends ProductRowPrecisionChecks(DeepWindow.jet64)
class Jet64PrivateSpec extends PrivateChecks(DeepWindow.jet64)

class Jet64SettingsSpec extends AnyFlatSpec {
  it should "retain the cumulative controls inherited from pulse64" in {
    assert(DeepWindow.jet64 == DeepWindow.pulse64.copy(predictLoad = true))
  }
}

class Prism64Spec extends WindowChecks(DeepWindow.prism64)
class Prism64CapacitySpec extends WindowCapacityChecks(DeepWindow.prism64)
class Prism64ProductSpec extends ProductPrecisionChecks(DeepWindow.prism64)
class Prism64RowSpec extends ProductRowPrecisionChecks(DeepWindow.prism64)
class Prism64PrivateSpec extends PrivateChecks(DeepWindow.prism64)

class Prism64SettingsSpec extends AnyFlatSpec {
  it should "retain the cumulative controls inherited from pulse64" in {
    assert(DeepWindow.prism64 == DeepWindow.pulse64.copy(localDirection = true))
  }
}

class Sprint64Spec extends WindowChecks(DeepWindow.sprint64)
class Sprint64CapacitySpec extends WindowCapacityChecks(DeepWindow.sprint64)
class Sprint64ProductSpec extends ProductPrecisionChecks(DeepWindow.sprint64)
class Sprint64RowSpec extends ProductRowPrecisionChecks(DeepWindow.sprint64)
class Sprint64PrivateSpec extends PrivateChecks(DeepWindow.sprint64)

class Sprint64SettingsSpec extends AnyFlatSpec {
  it should "retain the cumulative controls inherited from jet64" in {
    assert(DeepWindow.sprint64 == DeepWindow.jet64.copy(leadInteger = true))
  }
}

class Trim64Spec extends WindowChecks(DeepWindow.trim64)
class Trim64CapacitySpec extends WindowCapacityChecks(DeepWindow.trim64)
class Trim64ProductSpec extends ProductPrecisionChecks(DeepWindow.trim64)
class Trim64RowSpec extends ProductRowPrecisionChecks(DeepWindow.trim64)
class Trim64PrivateSpec extends PrivateChecks(DeepWindow.trim64)

class Trim64SettingsSpec extends AnyFlatSpec {
  it should "retain the cumulative controls inherited from jet64" in {
    assert(DeepWindow.trim64 == DeepWindow.jet64.copy(splitPermission = true))
  }
}

class Glide64Spec extends WindowChecks(DeepWindow.glide64)
class Glide64CapacitySpec extends WindowCapacityChecks(DeepWindow.glide64)
class Glide64ProductSpec extends ProductPrecisionChecks(DeepWindow.glide64)
class Glide64RowSpec extends ProductRowPrecisionChecks(DeepWindow.glide64)
class Glide64PrivateSpec extends PrivateChecks(DeepWindow.glide64)

class Glide64SettingsSpec extends AnyFlatSpec {
  it should "retain the cumulative controls inherited from trim64" in {
    assert(DeepWindow.glide64 == DeepWindow.trim64.copy(resumeSuffix = true))
  }
}

class Crest64Spec extends WindowChecks(DeepWindow.crest64)
class Crest64CapacitySpec extends WindowCapacityChecks(DeepWindow.crest64)
class Crest64ProductSpec extends ProductPrecisionChecks(DeepWindow.crest64)
class Crest64RowSpec extends ProductRowPrecisionChecks(DeepWindow.crest64)
class Crest64PrivateSpec extends PrivateChecks(DeepWindow.crest64)

class Crest64SettingsSpec extends AnyFlatSpec {
  it should "retain the cumulative controls inherited from trim64" in {
    assert(DeepWindow.crest64 == DeepWindow.trim64.copy(localDirection = true))
  }
}

class Spark64Spec extends WindowChecks(DeepWindow.spark64)
class Spark64CapacitySpec extends WindowCapacityChecks(DeepWindow.spark64)
class Spark64ProductSpec extends ProductPrecisionChecks(DeepWindow.spark64)
class Spark64RowSpec extends ProductRowPrecisionChecks(DeepWindow.spark64)
class Spark64PrivateSpec extends PrivateChecks(DeepWindow.spark64)

class Spark64SettingsSpec extends AnyFlatSpec {
  it should "retain the cumulative controls inherited from crest64" in {
    assert(DeepWindow.spark64 == DeepWindow.crest64.copy(warmDirection = true, registerPreview = true))
  }
}
