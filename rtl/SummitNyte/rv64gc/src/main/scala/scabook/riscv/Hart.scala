// Licensed under the Solderpad Hardware License v 2.1
package scabook.riscv

import chisel3._
import chisel3.util._

class PlatformIO(terrace: Boolean=false) extends Bundle {
  val secondHit = if(terrace) Some(Output(Bool())) else None
  val startWalk = if(terrace) Some(Output(Bool())) else None
  val resetPc = Input(UInt(64.W))
  val hart = Input(UInt(64.W))
  val pending = Input(UInt(12.W))
  val time = Input(UInt(64.W))
  val snoop = Input(Valid(UInt(64.W)))
  val fetch = new MemoryPort
  val mem = new MemoryPort
  val retire = Output(new Retirement)
  val trap = Output(new Trap)
  val pc = Output(UInt(64.W))
  val state = Output(UInt(4.W))
  val itlbMiss = Output(Bool())
  val dtlbMiss = Output(Bool())
  val walking = Output(Bool())
}

// Precise bring-up engine and serialized system path. All external writes
// require the oldest instruction, an accepted response and no access fault.
class SummitHart(p: Summit = Summit.bringup, lanes: Int = 0, snoops: Int = 0) extends Module {
  import X._
  val io = IO(new PlatformIO(p.lookaside.nonEmpty))
  val window = if (lanes > 0) Some(IO(new WindowLink(lanes,p.packing.exists(_.atlas),p.packing.exists(_.inlet)))) else None
  val invalidate = if (snoops>0) Some(IO(Input(Vec(snoops, Valid(UInt(64.W)))))) else None
  val held = window.map(_.hold).getOrElse(false.B)
  val boot :: fetch :: split :: execute :: memory :: product :: quotient :: floating :: fpCheck :: fpWrite :: Nil = Enum(10)
  val state = RegInit(boot)
  val pc = Reg(UInt(64.W))
  val raw = Reg(UInt(32.W))
  val x = RegInit(VecInit(Seq.fill(32)(0.U(64.W))))
  val fp = Reg(Vec(32,UInt(64.W)))
  val priv = Module(new Privilege(p.protectedMemory,p.sv48,p.packing.exists(_.inlet))).io
  val mmu = if (p.lookaside.nonEmpty) Module(new TerraceMmu(p,1)).io(0)
    else Module(new Sv39(p)).io
  io.secondHit.foreach(_ := mmu.secondHit.get)
  io.startWalk.foreach(_ := mmu.startWalk.get)
  val i = Compressed(raw)
  val op = i(6,0)
  val rd = i(11,7)
  val rs1 = i(19,15)
  val rs2 = i(24,20)
  val a = x(rs1)
  val b = x(rs2)
  val f = i(14,12)
  val fall = next(pc,raw)
  val isM = member(op,51,59) && i(31,25) === 1.U && (!op(3) || f === 0.U || f(2))
  val isFP = member(op,67,71,75,79,83)
  val isFPmem = member(op,7,39)
  val isA = op === 47.U
  val amofn = i(31,27)
  val lr = isA && amofn === 2.U
  val sc = isA && amofn === 3.U
  val store = member(op,35,39) || (isA && !lr)
  val load = member(op,3,7)
  val fpEnabled = priv.status(14,13).orR
  private val binary16 = p.packing.exists(_.binary16)
  val vector = priv.vectors
  val vr = vector.map(_ => RegInit(VecInit(Seq.fill(32)(0.U(128.W)))))
  val vectorReadback = vr.map(regs => WireDefault(regs(rd)))
  val vEnabled = vector.map(_ => priv.status(10,9).orR).getOrElse(false.B)
  val vReady = vector.map(v => vEnabled && !v.current.bits(63)).getOrElse(false.B)
  // A scalar half result at a translation boundary also needs a single
  // trip through the shared pipes. FS, not vector state, authorizes it.
  val borrowHalf = binary16.B && fpEnabled && Delta.arithmetic(i,priv.frm)
  private val rounds = Cove.enabled(p)
  val roundSingle = vector.map(v => rounds.B && Cove.encoded(i) &&
    Cove.group(v.current.shape)).getOrElse(false.B)
  val vSingle = state === execute && ((vReady && (Inlet.allowed(i,fpEnabled,priv.frm) ||
    roundSingle)) || borrowHalf)
  val vMemory = vector.map { v =>
    vReady && Inlet.memory(i,binary16) && f(1,0) === v.current.bits(4,3)
  }.getOrElse(false.B)
  val vIndex = vector.map(_.current.start).getOrElse(0.U(4.W))
  val vLength = vector.map(_.current.vl).getOrElse(0.U(3.W))
  vector.foreach { v =>
    v.advance.valid := false.B
    v.advance.bits := 0.U
    v.set.valid := false.B
    v.set.bits := 0.U.asTypeOf(new VConfig)
  }
  val access = (op === 3.U && f =/= 7.U) || (op === 35.U && !f(2)) ||
    (isFPmem && fpEnabled && (member(f,2,3) || (binary16.B && f === 1.U))) ||
    (isA && member(f,2,3) && member(amofn,0,1,2,3,4,8,12,16,20,24,28) && (!lr || !rs2.orR))
  val size = f(1,0)
  val addr = a + Mux(vMemory,vIndex << size,Mux(isA,0.U,Mux(store,immS(i),immI(i))))
  val misaligned = (addr(2,0) & VecInit(0.U,1.U,3.U,7.U)(size)).orR
  val fetching = (state === fetch && !held) || state === split
  val ifPC = Mux(state === split, pc + 2.U, pc)
  val boundary = state === fetch && !mmu.walking
  val interrupt = boundary && priv.interrupt.orR
  val retired = WireDefault(false.B)
  val trap = WireDefault(0.U.asTypeOf(new Trap))
  val nextPC = WireDefault(fall)
  val value = WireDefault(0.U(64.W))
  val intWrite = WireDefault(false.B)
  val floatWrite = WireDefault(false.B)
  val flags = WireDefault(0.U(5.W))
  def fault(cause: UInt, tval: UInt): Unit = {
    trap.valid := true.B
    trap.cause := cause
    trap.tval := tval
  }
  def illegal(): Unit = fault(2.U,raw)
  trap.pc := pc
  priv.hart := io.hart
  priv.time := io.time
  priv.pending := io.pending
  priv.inst := i
  priv.source := a
  priv.commit := retired
  priv.retired := retired.asUInt
  priv.trap := trap
  priv.flags := flags
  priv.dirty := retired && (floatWrite || (isFP && flags.orR))
  mmu.valid := (fetching && !interrupt) || state === memory
  mmu.address := Mux(fetching,ifPC,addr)
  mmu.exec := fetching
  mmu.store := !fetching && store
  mmu.flush := priv.invalidate
  mmu.mode := Mux(state === memory && priv.status(17),priv.status(12,11),priv.mode)
  mmu.status := priv.status
  mmu.satp := priv.satp
  mmu.adUpdate.foreach(_ := priv.adUpdate)
  def allow(a: UInt, size: UInt, mode: UInt, read: Bool, write: Bool, exec: Bool): Bool =
    priv.protection.map(_.permit(a,size,mode,read,write,exec)).getOrElse(true.B)
  val translated = mmu.ready && !mmu.pageFault && !mmu.accessFault
  // Validate the first parcel before access. Only check the second parcel
  // if the returned instruction actually occupies four bytes.
  val firstOK = allow(mmu.addressOut,1.U,priv.mode,false.B,false.B,true.B)
  val bothOK = allow(mmu.addressOut,2.U,priv.mode,false.B,false.B,true.B)
  io.fetch.valid := fetching && !interrupt && translated && !pc(0) && firstOK
  io.fetch.address := mmu.addressOut
  io.fetch.size := Mux(ifPC(11,0) === 4094.U || state === split,1.U,2.U)
  io.fetch.write := false.B
  io.fetch.data := 0.U
  io.itlbMiss := fetching && mmu.miss
  io.dtlbMiss := !fetching && mmu.miss
  io.walking := mmu.walking
  io.pc := pc
  io.state := state

  val alu = Module(new IntegerLane).io
  alu.i := i
  alu.pc := pc
  alu.fall := fall
  alu.a := a
  alu.b := b
  val mul = Module(new ProductLane(5)).io
  mul.valid := state === execute && isM && !f(2)
  mul.kill := false.B
  mul.tag := rd
  mul.a := a
  mul.b := b
  mul.func := f(1,0)
  mul.narrow := op(3)
  val div = Module(new QuotientLane).io
  div.start := state === execute && isM && f(2)
  div.kill := false.B
  div.a := a
  div.b := b
  div.rem := f(1)
  div.unsigned := f(0)
  div.narrow := op(3)
  val fl = Module(new FloatingLane(p.fastFp)).io
  fl.start := state === floating
  // Keep the instruction and all source operands aligned. Check legality
  // only once the registered copy belongs to this instruction.
  def readFp(v: UInt): UInt = if(p.stages.assist) RegEnable(v,state === execute) else v
  fl.inst := readFp(i)
  fl.a := readFp(fp(rs1))
  fl.b := readFp(fp(rs2))
  fl.c := readFp(fp(i(31,27)))
  fl.x := readFp(a)
  fl.frm := readFp(priv.frm)

  val reserved = RegInit(false.B)
  val location = Reg(UInt(64.W))
  val extent = Reg(UInt(2.W))
  val sharedLoss = invalidate.map(_.map(s => s.valid && s.bits(63,3) === location(63,3)).reduce(_ || _))
  val lost = (io.snoop.valid && io.snoop.bits(63,3) === location(63,3)) ||
    sharedLoss.getOrElse(false.B)
  val success = reserved && !lost && location === mmu.addressOut && extent === size
  val old = io.mem.read
  val loadData = MuxLookup(f,old)(Seq(0.U -> sx(old(7,0)),1.U -> sx(old(15,0)),2.U -> word(old),
    4.U -> old(7,0),5.U -> old(15,0),6.U -> old(31,0)))
  val inRam = mmu.addressOut(63,28) === 8.U
  val dataOK = allow(mmu.addressOut,size,mmu.mode,load || (isA && !sc),store,false.B)
  val walkRead = allow(mmu.mem.address,3.U,1.U,true.B,false.B,false.B)
  val walkWrite = allow(mmu.mem.address,3.U,1.U,false.B,true.B,false.B)
  val walkOK = walkRead && (!p.protectedMemory.B || mmu.mem.address(55,28) === 8.U)
  val denyUpdate = mmu.mem.write && !walkWrite
  val port = state === memory && translated && (!isA || inRam) && dataOK
  io.mem.valid := Mux(mmu.walking,mmu.mem.valid && walkOK,port)
  io.mem.address := Mux(mmu.walking,mmu.mem.address,mmu.addressOut)
  io.mem.size := Mux(mmu.walking,mmu.mem.size,size)
  val offset = (vIndex << size) << 3
  val vStore = vr.map(regs => (regs(rd) >> offset)(63,0)).getOrElse(0.U)
  val storeValue = Mux(vMemory,vStore,Mux(isFPmem,fp(rs2),Mux(isA && !sc,Atomic(amofn,old,b,size === 2.U),b)))
  io.mem.write := Mux(mmu.walking,mmu.mem.write && walkOK && walkWrite,port && store && (!sc || success))
  io.mem.data := Mux(mmu.walking,mmu.mem.data,storeValue)
  mmu.mem.ready := io.mem.ready || !walkOK
  mmu.mem.read := old
  mmu.mem.error := io.mem.error || !walkOK || denyUpdate
  when(lost || (io.mem.valid && io.mem.ready && io.mem.write && io.mem.address(63,3) === location(63,3))) {
    reserved := false.B
  }
  window.foreach { w =>
    // The precise path owns traps, atomics, CSRs, translation misses and
    // devices. Legacy windows require a uniform bare mapping. Atlas also
    // borrows a page after the precise path certified that access class.
    val bare = priv.mode === 3.U || !priv.satp(63)
    val grant = priv.protection.map(_.uniformRam(priv.mode)).getOrElse(true.B)
    val certified = w.pages.map { view =>
      val proof = Reg(new PageViews)
      val clear = reset.asBool || priv.invalidate || trap.valid ||
        (retired && op === 115.U)
      val cacheable = !bare && !priv.status(17) && inRam &&
        priv.protection.get.wholePage(mmu.addressOut)
      val instruction = io.fetch.valid && io.fetch.ready && !io.fetch.error
      val access = state === memory && retired && !isA
      proof.fetch.capture(clear,cacheable && instruction,ifPC,mmu.addressOut)
      proof.read.capture(clear,cacheable && access && load,addr,mmu.addressOut)
      proof.write.capture(clear,cacheable && access && store,addr,mmu.addressOut)
      proof.translated := false.B
      view := proof
      view.translated := !bare
      !bare && proof.fetch.resolve(pc).orR && pc(11,0) <= (4096-4*p.packing.get.delivery.get.scan).U
    }.getOrElse(false.B)
    when(held) { assert(vSingle || (bare && grant) || (!bare && w.pages.isDefined.B)) }
    w.vectors.foreach { v =>
      v.regs := vr.get
      v.loaded := vectorReadback.get
      v.config := vector.get.current.shape
      v.enabled := vReady && !vIndex.orR
      v.single.valid := vSingle
      v.single.bits := i
    }
    w.offer := vSingle || boundary && !interrupt && !pc(0) && !priv.status(17) && !reserved &&
      ((bare && grant && pc(63,28) === 8.U) || certified)
    w.interrupt := interrupt
    w.x := x
    w.f := fp
    w.fs := fpEnabled
    w.frm := priv.frm
    w.mode := priv.mode
    w.pc := pc
    when(held) {
      assert((boundary || vSingle) && !retired && !trap.valid)
      priv.retired := PopCount(w.commit.map(_.valid))
      for (c <- w.commit) {
        when(c.valid && !c.fp && c.rd.orR) { x(c.rd) := c.data }
        when(c.valid && c.fp) { fp(c.rd) := c.data }
      }
      if (p.fastFp) {
        val retiredFp = w.commit.map(c => c.valid && c.fp)
        priv.dirty := retiredFp.reduce(_ || _)
        priv.flags := w.commit.map(c => Mux(c.valid && c.fp,c.flags,0.U)).reduce(_ | _)
      }
      w.vectors.foreach { v =>
        val valid = w.commit.map(c => c.valid && (Inlet.arithmetic(c.insn) ||
          (rounds.B && Cove.encoded(c.insn))))
        for(j <- valid.indices) {
          when(valid(j)) { vr.get(w.commit(j).insn(11,7)) := v.data(j) }
        }
        when(valid.reduce(_ || _)) {
          vector.get.advance.valid := true.B
        }
        when(vSingle && w.commit(0).valid) { state := fetch }
        val vf = valid.indices.map(j => valid(j) && Inlet.arithmetic(w.commit(j).insn) && !Inlet.integer(w.commit(j).insn)).reduce(_ || _)
        when(vf) {
          priv.dirty := true.B
          priv.flags := w.commit.map(c => Mux(c.valid && (c.fp || Inlet.arithmetic(c.insn)),c.flags,0.U)).reduce(_ | _)
        }
      }
      when(w.commit.map(_.valid).reduce(_ || _)) { pc := w.resume }
    }.otherwise { assert(!w.commit.map(_.valid).reduce(_ || _)) }
  }
  when(state === boot) {
    pc := io.resetPc
    state := fetch
  }
  when(fetching) {
    when(interrupt) { fault(priv.interrupt,0.U) }
      .elsewhen(pc(0)) { fault(0.U,pc) }
      .elsewhen(mmu.ready) {
        when(mmu.pageFault) { fault(12.U,ifPC) }
          .elsewhen(mmu.accessFault || !firstOK || (io.fetch.ready && io.fetch.error)) { fault(1.U,ifPC) }
          .elsewhen(io.fetch.ready) {
            val first = io.fetch.read(15,0)
            when(state === split) {
              raw := Cat(first,raw(15,0))
              state := execute
            }.elsewhen(first(1,0) =/= 3.U) {
              raw := first
              state := execute
            }.elsewhen(pc(11,0) === 4094.U) {
              raw := first
              state := split
            }.elsewhen(!bothOK) { fault(1.U,ifPC) }.otherwise {
              raw := io.fetch.read(31,0)
              state := execute
            }
          }
      }
  }
  when(state === execute && !held) {
    val setup = op===87.U && f===7.U && (!i(31) || i(30) || i(31,25)===64.U)
    when(setup && vEnabled) {
      vector.foreach { v =>
        val immediate = i(31,30)===3.U
        val typ = Mux(!i(31),i(30,20),Mux(immediate,i(29,20),b))
        val halfGroup = binary16.B && typ(5,3)===1.U
        val fits = !typ(63,8).orR && (typ(5,4)===1.U || halfGroup) && !typ(2,0).orR
        val count = Mux(halfGroup,8.U,Mux(typ(3),2.U,4.U))
        val avl = Mux(immediate,rs1,Mux(rs1.orR,a,Mux(rd.orR,count,v.current.vl)))
        val len = Mux(fits,Mux(avl<count,avl(3,0),count),0.U)
        v.set.valid := true.B
        v.set.bits.bits := Mux(fits,typ,(BigInt(1)<<63).U)
        v.set.bits.start := 0.U
        v.set.bits.vl := len
        value := len
        intWrite := true.B
        retired := true.B
      }
    }.elsewhen(vMemory) {
      when(vIndex >= vLength) {
        retired := true.B
        vector.foreach(_.advance.valid := true.B)
      }.elsewhen(misaligned) { fault(Mux(store,6.U,4.U),addr) }
        .otherwise { state := memory }
    }.elsewhen(alu.legal) {
      nextPC := alu.target
      value := alu.value
      intWrite := op =/= 99.U
      retired := true.B
    }.elsewhen(isM) { state := Mux(f(2),quotient,product) }
      .elsewhen(isFP && fpEnabled && (p.stages.assist.B || fl.legal)) {
        state := (if(p.stages.assist) fpCheck else floating)
      }
      .elsewhen(access) {
        when(misaligned) { fault(Mux(store,6.U,4.U),addr) }.otherwise { state := memory }
      }.elsewhen(op === 15.U && f < 2.U) { retired := true.B }
      .elsewhen(i === "h00000073".U) { fault(8.U + priv.mode,0.U) }
      .elsewhen(i === "h00100073".U) { fault(3.U,pc) }
      .elsewhen(op === 115.U && priv.legal) {
        when(i === "h30200073".U || i === "h10200073".U) { nextPC := priv.epc }
        value := priv.csr
        intWrite := f.orR
        retired := true.B
      }.otherwise { illegal() }
  }
  when(state === product && mul.out.valid) {
    assert(mul.dest === rd)
    intWrite := true.B
    value := mul.out.bits
    retired := true.B
  }
  when(state === quotient && div.out.valid) {
    intWrite := true.B
    value := div.out.bits
    retired := true.B
  }
  val completedFp = state === floating && fl.done
  def finishFp(result: UInt, toInt: Bool, accrued: UInt): Unit = {
    intWrite := toInt
    floatWrite := !toInt
    value := result
    flags := accrued
    retired := true.B
  }
  if(p.stages.assist) {
    val result = RegEnable(fl.result,completedFp)
    val toInt = RegEnable(fl.toInt,completedFp)
    val accrued = RegEnable(fl.flags,completedFp)
    when(state === fpCheck) {
      when(fl.legal) { state := floating }.otherwise { illegal() }
    }
    when(completedFp) { state := fpWrite }
    when(state === fpWrite) { finishFp(result,toInt,accrued) }
  } else {
    when(completedFp) { finishFp(fl.result,fl.toInt,fl.flags) }
  }
  when(state === memory && mmu.ready) {
    when(mmu.pageFault) { fault(Mux(store,15.U,13.U),addr) }
      .elsewhen(mmu.accessFault || !dataOK || (isA && !inRam) || (io.mem.ready && io.mem.error)) {
        fault(Mux(store,7.U,5.U),addr)
      }.elsewhen(io.mem.ready && vMemory) {
        vector.foreach { v =>
          val last = vIndex+1.U >= vLength
          v.advance.valid := true.B
          v.advance.bits := Mux(last,0.U,vIndex+1.U)
          when(load) {
            val mask = Mux(size===1.U,"hffff".U,Mux(size===2.U,"hffffffff".U,"hffffffffffffffff".U))
            val original = vr.get(rd)
            val assembled = ((original & ~(mask << offset)) | ((old & mask) << offset))(127,0)
            vr.get(rd) := assembled
            vectorReadback.get := assembled
          }
          retired := last
        }
      }.elsewhen(io.mem.ready) {
        when(lr) {
          reserved := true.B
          location := mmu.addressOut
          extent := size
        }
        when(sc) { reserved := false.B }
        intWrite := (load && !isFPmem) || isA
        floatWrite := load && isFPmem
        value := Mux(sc,(!success).asUInt,Mux(isFPmem && size === 2.U,
          Cat("hffffffff".U(32.W),old(31,0)),
          Mux(isFPmem && size===1.U,Delta.box(old(15,0)),loadData)))
        retired := true.B
      }
  }
  when(retired) {
    assert(!trap.valid)
    when(intWrite && rd.orR) { x(rd) := value }
    when(floatWrite) { fp(rd) := value }
    pc := nextPC
    state := fetch
  }
  when(trap.valid) {
    pc := priv.vector
    reserved := false.B
    state := fetch
  }
  io.trap := trap
  io.retire.valid := retired
  io.retire.pc := pc
  io.retire.insn := raw
  io.retire.mode := priv.mode
  io.retire.rd := Mux(intWrite || floatWrite,rd,0.U)
  io.retire.fp := floatWrite
  io.retire.data := Mux((intWrite && rd.orR) || floatWrite,value,0.U)
  io.retire.flags := flags
  assert(!x(0).orR)
  when(io.mem.write) { assert(io.mem.valid) }
}

object GenerateSummit extends App {
  val name = args.headOption.getOrElse("hart")
  val dut: () => RawModule = name match {
    case "cairn10" =>
      () => new Confluence(Summit.fjord10,Some(RelayPlan()),fold=true,grove=Some(GrovePlan(cairn=true)))
    case "fjord10" =>
      () => new Confluence(Summit.fjord10,Some(RelayPlan()),fold=true,grove=Some(GrovePlan()))
    case "harbor10" =>
      () => new Confluence(Summit.harbor10,Some(RelayPlan()),fold=true,grove=Some(GrovePlan()))
    case name @ ("cove10" | "cove10x6") =>
      () => new Confluence(Summit.cove10(if(name=="cove10") 2 else 6),
        Some(RelayPlan()),fold=true,grove=Some(GrovePlan()))
    case "delta10" =>
      () => new Confluence(Summit.delta10,Some(RelayPlan()),fold=true,grove=Some(GrovePlan()))
    case "horizon10" =>
      () => new Confluence(Summit.horizon10,Some(RelayPlan()),fold=true,grove=Some(GrovePlan()))
    case name @ ("rapids10" | "rapids10x4") =>
      () => new Confluence(Summit.rapids(if(name=="rapids10") 2 else 4),
        Some(RelayPlan()),fold=true,grove=Some(GrovePlan()))
    case "rapids-mul" => () => new RapidsProduct(9)
    case "rapids-div" => () => new RapidsDivide()
    case "basin10" =>
      () => new Confluence(Summit.basin10,Some(RelayPlan()),fold=true,grove=Some(GrovePlan()))
    case "estuary10" =>
      () => new Confluence(Summit.estuary10,Some(RelayPlan()),fold=true,grove=Some(GrovePlan()))
    case "inlet10" =>
      () => new Confluence(Summit.inlet10,Some(RelayPlan()),fold=true,grove=Some(GrovePlan()))
    case "shoal10" =>
      () => new Confluence(Summit.shoal10,Some(RelayPlan()),fold=true,grove=Some(GrovePlan()))
    case "atlas10" =>
      () => new Confluence(Summit.atlas10,Some(RelayPlan()),fold=true,grove=Some(GrovePlan()))
    case "brook10" =>
      () => new Confluence(Summit.brook10,Some(RelayPlan()),fold=true,grove=Some(GrovePlan()))
    case "terrace-metered" => () => new TerraceSlice(TerracePlan(),metered=true)
    case "tide10" =>
      () => new Confluence(Summit.tide10,Some(RelayPlan()),fold=true,grove=Some(GrovePlan()))
    case "weave10" =>
      () => new Confluence(Summit.weave10,Some(RelayPlan()),fold=true,grove=Some(GrovePlan()))
    case k @ ("reach8" | "reach10") =>
      val width = k.stripPrefix("reach").toInt
      () => new Confluence(Summit.reach(width),Some(RelayPlan()),fold=true,grove=Some(GrovePlan()))
    case "grove" => () => new Confluence(Summit.terrace8,Some(RelayPlan()),fold=true,grove=Some(GrovePlan()))
    case "fold" => () => new Confluence(Summit.terrace8,Some(RelayPlan()),fold=true)
    case "relay" => () => new Confluence(Summit.terrace8,Some(RelayPlan()))
    case "confluence" => () => new Confluence(Summit.terrace8)
    case "terrace8" => () => new SummitSystem(Summit.terrace8)
    case "terrace4" => () => new SummitSystem(Summit.terrace4)
    case "terrace48-hart" => () => new SummitHart(Summit.terrace48Hart)
    case "terrace48-walk" => () => new TerraceMmu(Summit.terrace48Hart,4)
    case "terrace-hart" => () => new SummitHart(Summit.terraceHart)
    case "terrace-walk" => () => new TerraceMmu(Summit.terraceHart,4)
    case "terrace" => () => new TerraceSlice(TerracePlan())
    case "terrace-pair" => () => new TerraceSlice(TerracePlan(cores=2))
    case "terrace-small" => () => new TerraceSlice(TerracePlan(iBytes=16384,iWays=2,dBytes=32768,dWays=4,l2Bytes=262144,l2Ways=4,sharedBytes=524288,sharedWays=4))
    case "terrace-narrow" => () => new TerraceSlice(TerracePlan(dBytes=65536,dWays=4))
    case "terrace-three" => () => new TerraceSlice(TerracePlan(dWays=3))
    case "terrace-half" => () => new TerraceSlice(TerracePlan(line=32,banks=4,readPorts=1))
    case "piped" => () => new SummitHart(Summit.bringup.copy(fastFp=true))
    case "read-pair" => () => new Spatial(Summit.twoReads(Summit.eight))
    case "read-pair-twin" => () => new Spatial(Summit.twoReads(Summit.guardedTwin))
    case "four-banks" => () => new Spatial(Summit.fourBanks)
    case "one-record" => () => new Spatial(Summit.oneRecord)
    case "guarded" => () => new SummitSystem(Summit.guarded)
    case "guarded-twin" => () => new Spatial(Summit.guardedTwin)
    case "flight" => () => new SummitSystem(Summit.flight)
    case "split" => () => new SummitSystem(Summit.splitScan)
    case "crest-twin-meter" => () => new Spatial(Summit.crestTwin,measured=true)
    case "crest-twin" => () => new Spatial(Summit.crestTwin)
    case "crest4" => () => new SummitSystem(Summit.crest4)
    case "crest8" => () => new SummitSystem(Summit.crest8)
    case "paired" => () => new SummitSystem(Summit.paired)
    case "flight-hart" => () => new SummitHart(Summit.bringup.copy(fastFp=true,stages=Stages.flight))
    case "twin" => () => new Spatial(Summit.spatial.copy(fastFp=true,stages=Stages.flight))
    case "six" => () => new SummitSystem(Summit.six)
    case "shoal-element" => () => new ShoalElement(12)
    case "fma" => () => new FmaPipe(9)
    case "protected" => () => new SummitHart(Summit.bringup.copy(protectedMemory=true))
    case "hart" => () => new SummitHart()
    case "window" => () => new Window(Summit.eight)
    case "spatial" => () => new Spatial(Summit.spatial)
    case "hierarchy" => () => new Spatial(Summit.eight)
    case "bank" => () => new DataBank(Summit.eight)
    case "wide" => () => new SummitSystem(Summit.eight)
    case "small" => () => new SummitSystem(Summit.scale(160))
    case "large" => () => new SummitSystem(Summit.scale(640))
    case "mul" => () => new ProductLane(9)
    case "div" => () => new QuotientLane()
    case "fpu" => () => new FloatingLane()
    case "alu" => () => new IntegerLane()
    case "mmu" => () => new Sv39(Summit.bringup)
    case _ => throw new IllegalArgumentException("Unknown SummitNyte target: " + name)
  }
  _root_.circt.stage.ChiselStage.emitSystemVerilogFile(dut(),args=Array("--target-dir","generated/"+name),
    firtoolOpts=Array("--disable-all-randomization","--strip-debug-info","--split-verilog",
      "--lowering-options=disallowLocalVariables,disallowPackedArrays"))
}
