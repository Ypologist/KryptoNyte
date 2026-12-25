// Licensed under the Solderpad Hardware License v 2.1
package scabook.riscv

class DeepSpec extends WindowChecks(DeepWindow.config)

class CreditSpec extends WindowChecks(DeepWindow.credit)

class Names72Spec extends WindowChecks(DeepWindow.names72)
class Names76Spec extends WindowChecks(DeepWindow.names76)

class RetimedSpec extends WindowChecks(DeepWindow.config.copy(retimed = true))

class DrainSpec extends WindowChecks(DeepWindow.config.copy(retimed = true, drain = true))

class FusionSpec extends WindowChecks(
  DeepWindow.config.copy(retimed = true, drain = true, fusion = true))

class Fusion2Spec extends WindowChecks(
  DeepWindow.config.copy(retimed = true, drain = true, fusion = true, splitTarget = true))

class IndexedSpec extends WindowChecks(
  DeepWindow.config.copy(retimed = true, drain = true, indexed = true))

class StreamSpec extends WindowChecks(
  DeepWindow.config.copy(retimed = true, drain = true, stream = true))

class SustainedSpec extends WindowChecks(DeepWindow.sustained)

class BtbSpec extends WindowChecks(DeepWindow.btb(32))
class BtbRowSpec extends RowPrecisionChecks(DeepWindow.btb(32))
class BtbifSpec extends WindowChecks(DeepWindow.btbIf)
class BtbifRowSpec extends RowPrecisionChecks(DeepWindow.btbIf)

class TagSpec extends WindowChecks(DeepWindow.tag)
class TagRowSpec extends RowPrecisionChecks(DeepWindow.tag)
class TagReturnSpec extends ReturnChecks(DeepWindow.tag)

class RelaySpec extends WindowChecks(DeepWindow.relay)
class RelayRowSpec extends RowPrecisionChecks(DeepWindow.relay)
class RelayReturnSpec extends ReturnChecks(DeepWindow.relay)

class AheadSpec extends WindowChecks(DeepWindow.ahead)
class AheadRowSpec extends RowPrecisionChecks(DeepWindow.ahead)
class AheadReturnSpec extends ReturnChecks(DeepWindow.ahead)

class StackSpec extends WindowChecks(DeepWindow.stack)
class StackRowSpec extends RowPrecisionChecks(DeepWindow.stack)

class RasSpec extends WindowChecks(DeepWindow.ras)
class RasRowSpec extends RowPrecisionChecks(DeepWindow.ras)
class RasTargetSpec extends TargetChecks(DeepWindow.ras)

// Exercise the instrumented control through the same testOnly pattern.
class TagwatchSpec extends WindowChecks(DeepWindow.tagWatch)
class TagwatchFlightSpec extends BranchFlightChecks(DeepWindow.tagWatch)

class TandemSpec extends WindowChecks(DeepWindow.tandem)
class TandemRowSpec extends RowPrecisionChecks(DeepWindow.tandem)
class TandemReturnSpec extends ReturnChecks(DeepWindow.tandem)
class TandemPrecisionSpec extends SteeringChecks(DeepWindow.tandem)
class TandemBypassSpec extends BypassChecks(DeepWindow.tandem)
class TandemFlightSpec extends BranchFlightChecks(DeepWindow.tandem)

class ScoutSpec extends WindowChecks(DeepWindow.scout)
class ScoutRowSpec extends RowPrecisionChecks(DeepWindow.scout)
class ScoutReturnSpec extends ReturnChecks(DeepWindow.scout)
class ScoutPrecisionSpec extends SteeringChecks(DeepWindow.scout)
class ScoutBypassSpec extends BypassChecks(DeepWindow.scout)
class ScoutFlightSpec extends BranchFlightChecks(DeepWindow.scout)
class ScoutPreviewSpec extends PreviewChecks(DeepWindow.scout)

class CoupledSpec extends WindowChecks(DeepWindow.coupled)
class CoupledRowSpec extends RowPrecisionChecks(DeepWindow.coupled)
class CoupledReturnSpec extends ReturnChecks(DeepWindow.coupled)
class CoupledPrecisionSpec extends SteeringChecks(DeepWindow.coupled)
class CoupledBypassSpec extends BypassChecks(DeepWindow.coupled)
class CoupledFlightSpec extends BranchFlightChecks(DeepWindow.coupled)
class CoupledPreviewSpec extends PreviewChecks(DeepWindow.coupled)

class CoupledConfigSpec extends org.scalatest.flatspec.AnyFlatSpec {
  it should "bind packet observers to the measured four-bank, eight-row Tag control" in {
    for (n <- Seq(4, 8, 16, 32, 64, 128))
      assert(DeepWindow.tag.copy(routes = n).routes == n)
    for (n <- Seq(-1, 2, 12, 256))
      assertThrows[IllegalArgumentException](DeepWindow.tag.copy(routes = n))
    assertThrows[IllegalArgumentException](DeepWindow.tandem.copy(entries = 64))
    assertThrows[IllegalArgumentException](Window(observeBlocks = true))
    assertThrows[IllegalArgumentException](DeepWindow.relay.copy(probeLoads = true))
  }
}

class CheckpointSpec extends WindowChecks(DeepWindow.checkpoint)
class CheckpointRowSpec extends RowPrecisionChecks(DeepWindow.checkpoint)
class CheckpointReturnSpec extends ReturnChecks(DeepWindow.checkpoint)

class PrefixSpec extends WindowChecks(DeepWindow.prefix)
class PrefixRowSpec extends RowPrecisionChecks(DeepWindow.prefix)
class PrefixReturnSpec extends ReturnChecks(DeepWindow.prefix)

class D7mulSpec extends WindowChecks(DeepWindow.d7mul)

class Mul4Spec extends WindowChecks(DeepWindow.mul4)
