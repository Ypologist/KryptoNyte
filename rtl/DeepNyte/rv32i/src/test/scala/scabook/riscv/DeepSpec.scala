// Licensed under the Solderpad Hardware License v 2.1
package scabook.riscv

class DeepSpec extends WindowChecks(DeepWindow.config)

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

class AheadSpec extends WindowChecks(DeepWindow.ahead)
class AheadRowSpec extends RowPrecisionChecks(DeepWindow.ahead)
class AheadReturnSpec extends ReturnChecks(DeepWindow.ahead)

class StackSpec extends WindowChecks(DeepWindow.stack)
class StackRowSpec extends RowPrecisionChecks(DeepWindow.stack)

class RasSpec extends WindowChecks(DeepWindow.ras)
class RasRowSpec extends RowPrecisionChecks(DeepWindow.ras)
class RasTargetSpec extends TargetChecks(DeepWindow.ras)

class CheckpointSpec extends WindowChecks(DeepWindow.checkpoint)
class CheckpointRowSpec extends RowPrecisionChecks(DeepWindow.checkpoint)
class CheckpointReturnSpec extends ReturnChecks(DeepWindow.checkpoint)

class PrefixSpec extends WindowChecks(DeepWindow.prefix)
class PrefixRowSpec extends RowPrecisionChecks(DeepWindow.prefix)
class PrefixReturnSpec extends ReturnChecks(DeepWindow.prefix)
