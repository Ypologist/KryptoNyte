// Licensed under the Solderpad Hardware License v 2.1
package scabook.riscv

class UnifiedSpec extends WindowChecks(SpecuControls.configs("unified"))
class EarlySpec extends WindowChecks(SpecuControls.configs("early"))
class CombinedSpec extends WindowChecks(SpecuControls.configs("combined"))
class BalancedSpec extends WindowChecks(SpecuControls.configs("balanced"))
