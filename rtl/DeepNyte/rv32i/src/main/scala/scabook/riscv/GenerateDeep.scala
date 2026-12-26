// Licensed under the Solderpad Hardware License v 2.1
package scabook.riscv

import chisel3._
import scabook.multipliers.PipelinedMultiplier

object DeepWindow {
  val config = Window(width = 4, entries = 32, deep = true)
  // The original ten-stage window can reserve nine four-writer
  // packets before the first commit's old names are available again.
  // Keep all eight existing ROB rows and both head snapshots.
  val credit = config.copy(retimed = true, extraRegisters = 4)
  // Eight ROB rows and two pre-dispatch reservation packets can
  // occupy forty names. A further packet isolates coincident pressure.
  val names72 = credit.copy(extraRegisters = 8)
  val names76 = credit.copy(extraRegisters = 12)
  // Four destinations per cycle for twelve cycles from reservation
  // through delayed release. Keep the original eight four-slot rows.
  val sustained = config.copy(retimed = true, drain = true, stream = true,
    turnover = true, extraRegisters = 16)
  def btb(size: Int): Window = sustained.copy(btbEntries = size)
  val btbIf = btb(32).copy(classifyInFetch = true)
  val ras = btbIf.copy(returnDepth = 8)
  val stack = sustained.copy(returnDepth = 8)
  val ahead = stack.copy(steer = true)
  val relay = ahead.copy(relay = true)
  val tag = relay.copy(tagMatch = true)
  val tandem = tag.copy(routes = 32)
  val scout = tag.copy(probeLoads = true)
  val coupled = tandem.copy(probeLoads = true)
  val tagWatch = tag.copy(observeBlocks = true)
  val checkpoint = ahead.copy(checkpoint = true)
  val prefix = checkpoint.copy(stagedCut = true)
  val d7mul = config.copy(retimed = true, drain = true, multiply = Some { (a, b, fn) =>
    val unit = Module(new PipelinedMultiplier)
    unit.io.a := a
    unit.io.b := b
    unit.io.mulOp := fn
    unit.io.result
  })
  val mul4 = config.copy(retimed = true, drain = true, laneStages = LaneMultiplier.stages,
    multiply = Some { (a, b, fn) =>
      val unit = Module(new LaneMultiplier)
      unit.io.a := a
      unit.io.b := b
      unit.io.fn := fn
      unit.io.result
    })
  // Arithmetic and bypass are identical to mul4. A guaranteed exchange
  // covers a full ROB together with the rename and delayed-release groups.
  val mulflow = mul4.copy(stream = true, turnover = true, extraRegisters = 16)
  val rapid = mulflow.copy(privateLoads = true)
  val swift = rapid.copy(storeLookup = true)
  val paced = swift.copy(paceLoads = true)
  // Hold the Zmmul lanes and corrected private memory contract fixed.
  // Stack predicts canonical returns without the optional indirect BTB.
  val pstack = paced.copy(returnDepth = 8)
  val pahead = pstack.copy(steer = true)
  val ptag = pahead.copy(relay = true, tagMatch = true)
  // Same issue banks and WB reservations. Only short integer producers
  // can supply a consumer granted on the immediately following clock.
  val plink = ptag.copy(fastInteger = true)
  // Compare the queue and additional physical read port with Tag's
  // original two-clock integer path, independently of the one-clock trial.
  val pqueue = ptag.copy(storeDepth = 8)
  val ptwin = pqueue.copy(loadPorts = 2)
  // Move the circular age interval into EX1. Both ports still check
  // current address and data readiness when their EX2 beats arrive.
  val pslice = ptwin.copy(balanceStores = true)
  // Controlled interaction of the one-clock bypass with both read ports.
  val pburst = pslice.copy(fastInteger = true)
  // Resolve permission in EX2, select the captured store data at WB.
  val pfinish = pburst.copy(finishStores = true)
  val muladd = mulflow.copy(compound = Some { (a, b, fn, addend) =>
    val unit = Module(new LaneMultiplier(withAdd = true))
    unit.io.a := a
    unit.io.b := b
    unit.io.fn := fn
    unit.io.addend.get := addend
    (unit.io.result, unit.io.sum.get)
  })
  // Match Flow32, including four spare rows of physical names.
  val flow64 = mulflow.copy(entries = 64)
  // Same compound datapath as muladd. Only the resident window grows.
  val pair64 = muladd.copy(entries = 64)
  // Keep all Pfinish controls. Resize every ROB-indexed structure and
  // the PRF together, as in Flow64 (16 rows, 112 names, 7-bit tickets).
  val carry64 = pfinish.copy(entries = flow64.entries)
  // The very next group after an RR bypass can already use both
  // values. Sample that group even as it enters a vacant issue slot.
  val launch64 = carry64.copy(dispatchReady = true)
  val pulse64 = carry64.copy(holdPulse = true)
  val surge64 = pulse64.copy(productReady = true)
  val prism64 = pulse64.copy(localDirection = true)
  val jet64 = pulse64.copy(predictLoad = true)
  val sprint64 = jet64.copy(leadInteger = true)
  val stride64 = pulse64.copy(responseWake = true)
  val trim64 = jet64.copy(splitPermission = true)
  val glide64 = trim64.copy(resumeSuffix = true)
  val crest64 = trim64.copy(localDirection = true)
  val spark64 = crest64.copy(warmDirection = true, registerPreview = true)
  val rejoin64 = spark64.copy(checkpoint = true, stagedCut = true)
  val splice64 = spark64.copy(splice = true)
  val weave64 = rejoin64.copy(splice = true)
  val chain64 = weave64.copy(leadInteger = true)
  val reach64 = weave64.copy(resumeSuffix = true, serviceTurn = true)
  val bridge64 = reach64.copy(targetFetch = true)
  val shelter64 = bridge64.copy(spareRead = true)
  val pivot64 = shelter64.copy(prepareTurn = true)
}

object GenerateDeep extends App {
  val mul = args.lastOption.contains("zmmul")
  val names = if (mul) args.dropRight(1) else args
  val packed = names.toList match {
    case List("ribbon64") => Some(PackedConfig())
    case List("weft64") => Some(PackedConfig(pace = true))
    case List("dash64") => Some(PackedConfig(pace = true, loadGap = 2))
    case List("step64") => Some(PackedConfig(pace = true, loadGap = 2, continueStore = true))
    case List("pool64") => Some(PackedConfig(pace = true, loadGap = 2, continueStore = true, pooled = true))
    case List("line64") => Some(PackedConfig(pace = true, loadGap = 3, continueStore = true, registerCut = true, stageWrites = true))
    case List("pool128") => Some(PackedConfig(entries = 128, pace = true, loadGap = 2, continueStore = true, pooled = true))
    case List("silk64") => Some(PackedConfig(pace = true, loadGap = 2, continueStore = true, registerCut = true, stageWrites = true, localSelect = true))
    case List("flight64") => Some(PackedConfig(pace = true, loadGap = 2, continueStore = true, registerCut = true, pooled = true, aheadRead = true))
    case List("harp64") => Some(PackedConfig(pace = true, loadGap = 2, continueStore = true, registerCut = true, pooled = true, aheadRead = true, pattern = true))
    case List("turn64") => Some(PackedConfig(pace = true, loadGap = 2, continueStore = true, registerCut = true, pooled = true, aheadRead = true, pattern = true, refillDispatch = true))
    case List("span64") => Some(PackedConfig(pace = true, loadGap = 2, continueStore = true, registerCut = true, pooled = true, aheadRead = true, pattern = true, refillDispatch = true, linkLogic = true))
    case List("knot64") => Some(PackedConfig(pace = true, loadGap = 2, continueStore = true, registerCut = true, pooled = true, aheadRead = true, pattern = true, refillDispatch = true, linkLogic = true, secondBlock = true, cascade = true))
    case List("braid64") => Some(PackedConfig(pace = true, loadGap = 2, continueStore = true, registerCut = true, pooled = true, aheadRead = true, pattern = true, refillDispatch = true, linkLogic = true, secondBlock = true))
    case List("quay64") => Some(PackedConfig(pace = true, loadGap = 2, continueStore = true, registerCut = true, pooled = true, aheadRead = true, pattern = true, refillDispatch = true, linkLogic = true, registeredRead = true, stageWrites = true, prefixRank = true))
    case List("cove64") => Some(PackedConfig(pace = true, loadGap = 2, continueStore = true, registerCut = true, pooled = true, aheadRead = true, pattern = true, refillDispatch = true, linkLogic = true, registeredRead = true, stageWrites = true, striped = true, parallelRank = true))
    case List("bay64") => Some(PackedConfig(pace = true, loadGap = 2, continueStore = true, registerCut = true, pooled = true, aheadRead = true, pattern = true, refillDispatch = true, linkLogic = true, registeredRead = true, stageWrites = true, striped = true))
    case List("arc64") => Some(PackedConfig(pace = true, loadGap = 2, continueStore = true, registerCut = true, pooled = true, aheadRead = true, pattern = true, refillDispatch = true, linkLogic = true, registeredRead = true, stageWrites = true))
    case _ => None
  }
  require(!mul || packed.isEmpty, "Packed cores already implement Zmmul")
  def generate(): RawModule = packed.map(c => new PackedDeep(c)).getOrElse(
    new RiscvSpeculative(DeepSelection(names).copy(zmmul = mul)))
  val out = if (mul) "generated/zmmul/" + names.headOption.getOrElse("deep")
    else names.headOption.map(n => s"generated/$n").getOrElse("generated")
  _root_.circt.stage.ChiselStage.emitSystemVerilogFile(
    generate(), args = Array("--target-dir", out),
    firtoolOpts = Array("--disable-all-randomization", "--strip-debug-info",
      "--lowering-options=disallowLocalVariables,disallowPackedArrays"))
}

private object DeepSelection {
  def apply(args: Array[String]): Window = {
    require(args.isEmpty || (args.length == 1 &&
      Set("retimed", "credit", "names72", "names76", "drain", "fusion", "fusion2", "indexed", "stream", "sustained", "btb", "btbif", "ras", "stack", "ahead", "relay", "tag", "tagwatch", "scout", "coupled", "tandem", "checkpoint", "prefix", "d7mul", "mul4", "mulflow", "rapid", "swift", "pstack", "pahead", "ptag", "plink", "pqueue", "ptwin", "pslice", "pburst", "pfinish", "carry64", "launch64", "pulse64", "surge64", "spark64", "pivot64", "shelter64", "bridge64", "reach64", "chain64", "weave64", "splice64", "rejoin64", "crest64", "glide64", "trim64", "sprint64", "prism64", "jet64", "stride64", "paced", "muladd", "flow64", "pair64").contains(args.head)),
      "Expected a supported DeepWindow configuration")
    val fuse = args.contains("fusion") || args.contains("fusion2")
    if (args.contains("btb")) DeepWindow.btb(32)
      else if (args.contains("flow64")) DeepWindow.flow64
      else if (args.contains("pair64")) DeepWindow.pair64
      else if (args.contains("muladd")) DeepWindow.muladd
      else if (args.contains("rapid")) DeepWindow.rapid
      else if (args.contains("pstack")) DeepWindow.pstack
      else if (args.contains("pahead")) DeepWindow.pahead
      else if (args.contains("ptag")) DeepWindow.ptag
      else if (args.contains("plink")) DeepWindow.plink
      else if (args.contains("pqueue")) DeepWindow.pqueue
      else if (args.contains("ptwin")) DeepWindow.ptwin
      else if (args.contains("pslice")) DeepWindow.pslice
      else if (args.contains("pburst")) DeepWindow.pburst
      else if (args.contains("pfinish")) DeepWindow.pfinish
      else if (args.contains("carry64")) DeepWindow.carry64
      else if (args.contains("launch64")) DeepWindow.launch64
      else if (args.contains("pulse64")) DeepWindow.pulse64
      else if (args.contains("stride64")) DeepWindow.stride64
      else if (args.contains("jet64")) DeepWindow.jet64
      else if (args.contains("prism64")) DeepWindow.prism64
      else if (args.contains("sprint64")) DeepWindow.sprint64
      else if (args.contains("trim64")) DeepWindow.trim64
      else if (args.contains("glide64")) DeepWindow.glide64
      else if (args.contains("crest64")) DeepWindow.crest64
      else if (args.contains("rejoin64")) DeepWindow.rejoin64
      else if (args.contains("splice64")) DeepWindow.splice64
      else if (args.contains("weave64")) DeepWindow.weave64
      else if (args.contains("chain64")) DeepWindow.chain64
      else if (args.contains("reach64")) DeepWindow.reach64
      else if (args.contains("bridge64")) DeepWindow.bridge64
      else if (args.contains("shelter64")) DeepWindow.shelter64
      else if (args.contains("pivot64")) DeepWindow.pivot64
      else if (args.contains("spark64")) DeepWindow.spark64
      else if (args.contains("surge64")) DeepWindow.surge64
      else if (args.contains("paced")) DeepWindow.paced
      else if (args.contains("swift")) DeepWindow.swift
      else if (args.contains("mulflow")) DeepWindow.mulflow
      else if (args.contains("mul4")) DeepWindow.mul4
      else if (args.contains("d7mul")) DeepWindow.d7mul
      else if (args.contains("credit")) DeepWindow.credit
      else if (args.contains("names72")) DeepWindow.names72
      else if (args.contains("names76")) DeepWindow.names76
      else if (args.contains("scout")) DeepWindow.scout
      else if (args.contains("coupled")) DeepWindow.coupled
      else if (args.contains("tandem")) DeepWindow.tandem
      else if (args.contains("tagwatch")) DeepWindow.tagWatch
      else if (args.contains("tag")) DeepWindow.tag
      else if (args.contains("relay")) DeepWindow.relay
      else if (args.contains("prefix")) DeepWindow.prefix
      else if (args.contains("checkpoint")) DeepWindow.checkpoint
      else if (args.contains("ahead")) DeepWindow.ahead
      else if (args.contains("stack")) DeepWindow.stack
      else if (args.contains("ras")) DeepWindow.ras
      else if (args.contains("btbif")) DeepWindow.btbIf
      else if (args.contains("sustained")) DeepWindow.sustained else DeepWindow.config.copy(retimed = args.nonEmpty,
      drain = args.contains("drain") || args.contains("stream") || fuse || args.contains("indexed"), fusion = fuse,
      splitTarget = args.contains("fusion2"), indexed = args.contains("indexed"),
      stream = args.contains("stream"))
  }
}
