// Licensed under the Solderpad Hardware License v 2.1
package scabook.riscv

class PstackSpec extends WindowChecks(DeepWindow.pstack)
class PstackPrecisionSpec extends PrivateChecks(DeepWindow.pstack)
class PstackProductSpec extends ProductPrecisionChecks(DeepWindow.pstack)
class PstackRowSpec extends ProductRowPrecisionChecks(DeepWindow.pstack)

class PaheadSpec extends WindowChecks(DeepWindow.pahead)
class PaheadPrecisionSpec extends PrivateChecks(DeepWindow.pahead)
class PaheadProductSpec extends ProductPrecisionChecks(DeepWindow.pahead)
class PaheadRowSpec extends ProductRowPrecisionChecks(DeepWindow.pahead)

class PtagSpec extends WindowChecks(DeepWindow.ptag)
class PtagPrecisionSpec extends PrivateChecks(DeepWindow.ptag)
class PtagProductSpec extends ProductPrecisionChecks(DeepWindow.ptag)
class PtagRowSpec extends ProductRowPrecisionChecks(DeepWindow.ptag)

class PlinkSpec extends WindowChecks(DeepWindow.plink)
class PlinkPrecisionSpec extends PrivateChecks(DeepWindow.plink)
class PlinkProductSpec extends ProductPrecisionChecks(DeepWindow.plink)
class PlinkRowSpec extends ProductRowPrecisionChecks(DeepWindow.plink)

class PqueueSpec extends WindowChecks(DeepWindow.pqueue)
class PqueuePrecisionSpec extends PrivateChecks(DeepWindow.pqueue)
class PqueueProductSpec extends ProductPrecisionChecks(DeepWindow.pqueue)
class PqueueRowSpec extends ProductRowPrecisionChecks(DeepWindow.pqueue)

class PtwinSpec extends WindowChecks(DeepWindow.ptwin)
class PtwinPrecisionSpec extends PrivateChecks(DeepWindow.ptwin)
class PtwinProductSpec extends ProductPrecisionChecks(DeepWindow.ptwin)
class PtwinRowSpec extends ProductRowPrecisionChecks(DeepWindow.ptwin)

class PsliceSpec extends WindowChecks(DeepWindow.pslice)
class PslicePrecisionSpec extends PrivateChecks(DeepWindow.pslice)
class PsliceProductSpec extends ProductPrecisionChecks(DeepWindow.pslice)
class PsliceRowSpec extends ProductRowPrecisionChecks(DeepWindow.pslice)

class PburstSpec extends WindowChecks(DeepWindow.pburst)
class PburstPrecisionSpec extends PrivateChecks(DeepWindow.pburst)
class PburstProductSpec extends ProductPrecisionChecks(DeepWindow.pburst)
class PburstRowSpec extends ProductRowPrecisionChecks(DeepWindow.pburst)

class PfinishSpec extends WindowChecks(DeepWindow.pfinish)
class PfinishPrecisionSpec extends PrivateChecks(DeepWindow.pfinish)
class PfinishProductSpec extends ProductPrecisionChecks(DeepWindow.pfinish)
class PfinishRowSpec extends ProductRowPrecisionChecks(DeepWindow.pfinish)
