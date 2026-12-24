// Licensed under the Solderpad Hardware License v 2.1
package scabook.riscv

class DeepSpec extends WindowChecks(DeepWindow.config)

class RetimedSpec extends WindowChecks(DeepWindow.config.copy(retimed = true))

class DrainSpec extends WindowChecks(DeepWindow.config.copy(retimed = true, drain = true))

class D7mulSpec extends WindowChecks(DeepWindow.d7mul)

class Mul4Spec extends WindowChecks(DeepWindow.mul4)
