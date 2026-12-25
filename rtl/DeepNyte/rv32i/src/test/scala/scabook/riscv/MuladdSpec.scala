// Licensed under the Solderpad Hardware License v 2.1
package scabook.riscv

class MuladdSpec extends WindowChecks(DeepWindow.muladd)
class MuladdRowSpec extends ProductRowPrecisionChecks(DeepWindow.muladd)
class MuladdPrecisionSpec extends ProductPrecisionChecks(DeepWindow.muladd)
