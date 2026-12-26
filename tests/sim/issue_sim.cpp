// Licensed under the Solderpad Hardware License v 2.1
// Direct memory adapter for KryptoNyte's existing ELF and signature utilities.
#include "VScalar.h"
#if defined(D7_INDEXED) || defined(D7_BLOCKS) || defined(D7_LSU)
#include "VScalar___024root.h"
#endif
#ifdef PRODUCT_WINDOW_TRACE
#include "issue_study/d7mul/window_probe.h"
#endif
#include "elf_loader.h"
#include "issue_study/cache.h"
#include <vector>
#include <algorithm>
#include <array>
#include <cstdlib>
#include <fstream>
#include <iostream>
#include <stdexcept>
#include <string>

#ifdef D7_BLOCKS
#include "issue_study/block_counters.h"
#endif

struct Slot {
  bool valid;
  uint32_t pc, inst, rd, data;
  bool taken;
};
#define SLOT(i) Slot{bool(cpu.io_retire_##i##_valid), cpu.io_retire_##i##_pc, \
  cpu.io_retire_##i##_inst, cpu.io_retire_##i##_rd, cpu.io_retire_##i##_data, \
  bool(cpu.io_retire_##i##_taken)}
#define FETCH(i) cpu.io_fetch_##i##_inst = read32(cpu.io_fetchPc + 4*i); \
  cpu.io_fetch_##i##_error = false

int main(int argc, char** argv) try {
  std::string elf, signature, trace, log, binary;
  std::ofstream cadence;
  uint32_t tohost = 0;
  unsigned maxWait = 0;
#if defined(REORDER) || defined(SPECULATIVE)
  std::ofstream execution;
#endif
  uint64_t limit = 1000000;
#ifdef REGISTERED_RECOVERY
  uint64_t fetchEdges = 0;
#ifndef D7_INDEXED
  const bool trackCalls = std::getenv("D7_CALL_COUNTS") != nullptr;
  uint64_t fusedCalls = 0;
#endif
#ifdef D7_INDEXED
  uint64_t indexedLoads = 0, eligibleLoads = 0;
  uint32_t previousPC = 0, previousInst = 0;
#endif
#endif
  for (int i = 1; i < argc; ++i) {
    std::string key(argv[i]);
    if (++i == argc) throw std::runtime_error("missing value for " + key);
    if (key == "--elf") elf = argv[i];
    else if (key == "--bin") binary = argv[i];
    else if (key == "--tohost") tohost = std::stoul(argv[i], nullptr, 0);
#if defined(REORDER) || defined(SPECULATIVE)
    else if (key == "--execution") {
      execution.open(argv[i]);
      if (!execution) throw std::runtime_error("cannot open execution log");
#ifdef SPECULATIVE
      execution << "cycle rows pending issue_mask issue_pcs allocated freed bypass mem forwarded redirect retire_pcs";
#ifdef D7_AHEAD
      execution << " fetch_pc parked reused";
#ifdef D7_CHECKPOINT
      execution << " repair repaired_miss surviving";
#endif
#endif
#ifdef D7_LSU
      execution << " primary secondary ordered_store rob_block";
#ifdef D7_TWO_LOADS
      execution << " address_parts data_parts";
#ifdef D7_SPARE_READ
      execution << " moved";
#endif
#ifdef D7_LOAD_RETRY
      execution << " retry_previous";
#endif
#endif
#endif
#ifdef PRODUCT_WINDOW_TRACE
      execution << " rob_block prf_block free_names cleanup awake eligible banks joined linked";
#endif
      execution << '\n';
#else
      execution << "cycle entries head issue_tag issue_pc bypass_older mem commit_pc\n";
#endif
    }
#endif
    else if (key == "--wait-cycles") maxWait = std::stoul(argv[i]);
    else if (key == "--signature") signature = argv[i];
    else if (key == "--trace") trace = argv[i];
    else if (key == "--log") log = argv[i];
    else if (key == "--cadence") {
      cadence.exceptions(std::ios::badbit | std::ios::failbit);
      cadence.open(argv[i]);
      cadence << "cycle grants commits block memory";
#ifdef SPECULATIVE
      cadence << " rows pending rob prf bank redirect";
#endif
      cadence << '\n';
    }
    else if (key == "--max-cycles") limit = std::stoull(argv[i]);
    else throw std::runtime_error("unknown option " + key);
  }
  const bool bench = !binary.empty();
  if (bench ? (!elf.empty() || !tohost || log.empty()) : (elf.empty() || signature.empty()))
    throw std::runtime_error("need --elf and --signature, or --bin, --tohost and --log");
  Memory ram(0x80000000, 0x08000000);
  ElfSymbols symbols;
  constexpr uint32_t base = 0x80000000, size = 4 * 1024 * 1024;
  std::vector<uint8_t> bytes;
  if (bench) {
    std::ifstream input(binary, std::ios::binary | std::ios::ate);
    if (!input || input.tellg() <= 0 || input.tellg() > size)
      throw std::runtime_error("invalid benchmark binary");
    auto length = input.tellg();
    bytes.resize(size);
    if (!input.seekg(0).read(reinterpret_cast<char*>(bytes.data()), length))
      throw std::runtime_error("short benchmark read");
    symbols.tohost = tohost;
  } else {
    loadElfIntoMemory(elf, ram, symbols);
  }
  auto read32 = [&](uint32_t addr) -> uint32_t {
    if (!bench) return ram.read32(addr);
    uint32_t i = addr - base;
    if (i >= size) return 0;
    uint32_t word = 0;
    for (unsigned b = 0; b < 4 && i + b < size; ++b)
      word |= uint32_t(bytes[i + b]) << (8 * b);
    return word;
  };
  std::ios::sync_with_stdio(false);
  std::ofstream events, report;
  if (!trace.empty()) {
    events.open(trace);
    if (!events) throw std::runtime_error("cannot open trace");
    events << "cycle slot pc inst rd data\n";
  }
  if (!log.empty()) {
    report.open(log);
    if (!report) throw std::runtime_error("cannot open log");
  }
  auto& out = log.empty() ? std::cout : report;
  VScalar cpu;
#ifdef D7_BLOCKS
  BlockCounters observations;
#endif
  auto edge = [&]() {
    cpu.clock = 1;
    cpu.eval();
    cpu.clock = 0;
    cpu.eval();
  };
  cpu.clock = 0;
  cpu.reset = 1;
#ifdef D7_PROBE
  // The clocked direct RAM has no other writers or read side effects.
  cpu.permitPreview = std::getenv("D7_NO_PEEK") == nullptr;
#endif
#ifdef D7_LSU
  // Only direct, single-writer RAM. MMIO accesses take the ordered path.
#ifdef D7_TWO_LOADS
  unsigned wait2 = maxWait, served2 = 0;
  uint64_t offers2 = 0, simultaneous = 0, independent = 0;
  cpu.load2_ready = false;
  cpu.load2_error = false;
  cpu.load2_data = 0;
#endif
  cpu.permitPrivate = std::getenv("D7_ORDERED_ONLY") == nullptr;
  uint64_t eligible = 0, older = 0, passed = 0, covered = 0, early = 0, completed = 0;
#endif
  cpu.io_byteWindow = bench;
#ifdef DEEP_FP
  // ACT3 places 64-bit values on 32-bit signature boundaries.
  cpu.io_byteWindow = bench || std::getenv("DEEP_FP_BYTE_WINDOW") != nullptr;
#endif
  cpu.io_mem_ready = true;
  cpu.io_mem_error = false;
  edge();
  edge();
  cpu.reset = 0;
  uint64_t retired = 0, pairs = 0, branches = 0, taken = 0, jumps = 0, loads = 0, stores = 0;
  std::array<uint64_t, 5> groups{};
  study::Replay replay;
  unsigned delay = maxWait, transfers = 0;
#ifdef REORDER
  uint64_t outOfOrder = 0;
#endif
#ifdef SPECULATIVE
  uint64_t robFull = 0, prfFull = 0, contention = 0, bypass = 0, memConflict = 0, forwarded = 0;
#ifdef PRODUCT_PAIR
  uint64_t linkedGrants = 0, linkedRetired = 0;
#endif
  uint64_t pending = 0, occupied = 0, issued = 0, peakIssue = 0, predictedTaken = 0;
#ifdef CONTROL
  uint64_t excessReady = 0, imbalanced = 0, sameBank = 0, retiredMisses = 0;
#endif
  uint64_t recovering = 0, recoveryBubbles = 0, recoveries = 0, allocations = 0, releases = 0;
#endif
#ifdef D7_BTB
#ifdef D7_AHEAD
#ifdef D7_CHECKPOINT
  uint64_t repairs = 0, repairedMisses = 0, late = 0;
#endif
  uint64_t parkedCycles = 0, correctFetch = 0, wrongFetch = 0, branchLanes[5]{};
#endif
  uint64_t indirects = 0, targetHits = 0, wrongTargets = 0, indirectMiss = 0, branchMiss = 0;
  uint64_t returns = 0, returnHits = 0, returnWrong = 0;
  uint32_t previousOp = 0;
  uint64_t rasHit = 0, rasWrong = 0;
#endif
#ifdef DEEP_FP
  uint64_t launches = 0, chain = 0, peak = 0, bypasses = 0, cancels = 0, fpWrites = 0;
  const char* faultAddress = std::getenv("DEEP_FP_ERROR");
  const uint32_t inject = faultAddress ? std::stoul(faultAddress, nullptr, 0) : 0;
#endif
  std::array<uint64_t, 10> blocks{};
  for (uint64_t cycle = 1; cycle <= limit; ++cycle) {
    FETCH(0);
#ifdef D7_SCOUT_FETCH
    // Each port reads four consecutive words. Both addresses depend
    // only on registered state and are available before this eval().
#define EXTRA(i) cpu.fetch2_##i##_inst = read32(cpu.fetch2Pc + 4*i); \
                 cpu.fetch2_##i##_error = false
    EXTRA(0); EXTRA(1); EXTRA(2); EXTRA(3);
#undef EXTRA
#endif
#if ISSUE_WIDTH > 1
    FETCH(1);
#endif
#if ISSUE_WIDTH > 2
    FETCH(2);
#endif
#if ISSUE_WIDTH > 3
    FETCH(3);
#endif
#ifdef D7_LSU
#ifdef D7_TWO_LOADS
    // Independent read, sampled before the binding port writes this edge.
    // The RAM can return two windows even for the same physical word.
    cpu.load2_ready = wait2 == 0;
    cpu.load2_data = cpu.load2_valid ? read32(cpu.load2_addr) : 0;
#endif
    // The primary port cannot skip a delay on an early beat.
    cpu.io_mem_ready = delay == 0;
#else
    cpu.io_mem_ready = !cpu.io_mem_valid || delay == 0;
#endif
    cpu.io_mem_rdata = read32(cpu.io_mem_addr);
#ifdef DEEP_FP
    cpu.highIn = read32(cpu.io_mem_addr + 4);
    cpu.io_mem_error = cpu.io_mem_valid && ((faultAddress && cpu.io_mem_addr == inject) ||
        cpu.io_mem_addr - base > (bench ? size : 0x08000000u) - (cpu.wide ? 8u : 4u));
#endif
    cpu.eval();
#ifdef D7_BLOCKS
    observations.sample(cpu);
#endif
#ifdef DEEP_FP
    launches += cpu.trace_launch;
    chain = cpu.trace_launch ? chain + 1 : 0;
    peak = std::max(chain, peak);
    bypasses += cpu.trace_bypass;
    cancels += cpu.trace_cancel;
    fpWrites += cpu.trace_write;
#endif
    if (cpu.io_halted) {
#ifdef DEEP_FP
      if (!bench) ram.dumpSignature(symbols.begin_signature, symbols.end_signature, signature);
      std::cerr << "fcsr=" << unsigned(cpu.trace_fcsr) << " fpWrites=" << fpWrites << " ";
#endif
      std::cerr << "trap cause=" << unsigned(cpu.io_trap_cause) << std::hex
                << " pc=" << cpu.io_trap_pc << " tval=" << cpu.io_trap_tval << "\n";
      return 2;
    }
    // End the measurement at the tohost store, even with a younger
    // instruction retiring on the same edge.
    const bool transfer = cpu.io_mem_valid && cpu.io_mem_ready && !cpu.io_mem_error;
#ifdef D7_LSU
    const unsigned ramState = cpu.rootp->RiscvSpeculative__DOT__rapid_watchRamState;
    eligible += ramState >> 10;
    older += (ramState >> 10) && (ramState & 512);
    passed += (ramState & 256) && (ramState & 64);
    covered += (ramState & 128) && (ramState & 64);
    early += bool(ramState & 64);
#ifdef D7_TWO_LOADS
    const unsigned second = cpu.rootp->RiscvSpeculative__DOT__twin_watchRamSecond;
    eligible += second >> 4;
    older += (second >> 4) && (second & 8);
    passed += (second & 4) && (second & 1);
    covered += (second & 2) && (second & 1);
    early += second & 1;
    if (cpu.load2_valid) {
      if (!cpu.permitPrivate || cpu.load2_addr - base > size-4)
        throw std::runtime_error("invalid second RAM read");
      ++offers2;
      if (cpu.load2_ready) {
        ++served2;
        simultaneous += bool(ramState & 64);
        independent += cpu.io_mem_valid && !cpu.io_mem_ready;
        wait2 = maxWait ? ((2ull * served2 + 1) % (uint64_t(maxWait) + 1)) : 0;
      } else --wait2;
    }
    if ((second & 1) != unsigned(cpu.load2_valid && cpu.load2_ready && !cpu.load2_error))
      throw std::runtime_error("port two did not accept its own response");
#endif
    if (cpu.privateRead &&
        (cpu.io_mem_valid || cpu.io_mem_mask || cpu.io_mem_addr - base > size-4))
      throw std::runtime_error("private RAM contract violated");
    if (cpu.privateRead && cpu.io_mem_ready) {
      delay = maxWait ? (++transfers % (uint64_t(maxWait) + 1)) : 0;
    } else if (cpu.privateRead) --delay;
#endif
    if (transfer) delay = maxWait ? (++transfers % (uint64_t(maxWait) + 1)) : 0;
    else if (cpu.io_mem_valid) --delay;
#ifdef REORDER
    outOfOrder += cpu.execution_skippedOlder;
    if (execution.is_open()) {
      execution << std::dec << cycle << ' ' << unsigned(cpu.execution_occupancy)
                << ' ' << unsigned(cpu.execution_head) << ' ';
      if (cpu.execution_valid)
        execution << unsigned(cpu.execution_tag) << ' ' << std::hex << cpu.execution_pc;
      else execution << "- -";
      execution << ' ' << unsigned(cpu.execution_skippedOlder) << ' '
                << (!cpu.io_mem_valid ? "-" : transfer ? "ack" : "wait") << ' ';
      if (cpu.io_retire_0_valid) execution << std::hex << cpu.io_retire_0_pc;
      else execution << '-';
      execution << '\n';
    }
#endif
    const bool done = transfer && cpu.io_mem_addr == symbols.tohost &&
                      cpu.io_mem_mask == 15 && cpu.io_mem_wdata != 0;
    const Slot slots[] = { SLOT(0)
#if ISSUE_WIDTH > 1
      , SLOT(1)
#endif
#if ISSUE_WIDTH > 2
      , SLOT(2)
#endif
#if ISSUE_WIDTH > 3
      , SLOT(3)
#endif
    };
#ifdef SPECULATIVE
    robFull += cpu.events_blockedRob;
#ifdef REGISTERED_RECOVERY
    // Historical D7 capacity counter. This excludes visible ROB, PRF
    // and redirect blocks. A split store queue can independently hold
    // dispatch, so this is only an upper bound on those opportunities.
    // Do not equate it to actual fetches or useful instructions.
    fetchEdges += !cpu.events_blockedRob && !cpu.events_blockedPrf && !cpu.events_redirect;
#endif
    prfFull += cpu.events_blockedPrf;
    contention += cpu.events_contention;
    bypass += cpu.events_bypass;
    memConflict += cpu.events_memoryConflict;
    forwarded += cpu.events_forwarded;
    pending += cpu.events_pending;
    occupied += cpu.events_occupiedRows;
#ifdef PRODUCT_PAIR
    linkedGrants += cpu.events_pairGrant;
    linkedRetired += cpu.events_pairRetire;
#endif
    issued += cpu.io_issued;
    peakIssue = std::max(peakIssue, uint64_t(cpu.io_issued));
    predictedTaken += cpu.events_predictedTaken;
#ifdef D7_BTB
#ifdef D7_AHEAD
    if (cpu.events_earlyUsed && !(cpu.events_earlyParked && cpu.events_redirect))
      throw std::runtime_error("unvalidated early fetch");
    parkedCycles += cpu.events_earlyParked;
    correctFetch += cpu.events_earlyUsed;
    wrongFetch += cpu.events_redirect && cpu.events_earlyParked && !cpu.events_earlyUsed;
    if (bench) {
      // Instruction images are immutable during this study. Count
      // control transfers granted together, including wrong-path work.
      const uint32_t pcs[]{cpu.events_issuePc_0, cpu.events_issuePc_1,
                           cpu.events_issuePc_2, cpu.events_issuePc_3};
      unsigned ncontrol = 0;
      for (unsigned i = 0; i < 4; i++) {
        if (!(cpu.events_issueMask & (1u << i))) continue;
        const auto opcode = read32(pcs[i]) & 127;
        ncontrol += opcode == 99 || opcode == 103 || opcode == 111;
      }
      ++branchLanes[ncontrol];
    }
#endif
    // With registered recovery the last retiree on the preceding edge
    // identifies the branch. No younger lane can retire with a miss.
#ifdef D7_CHECKPOINT
    const bool atCleanup = cpu.events_redirect && !cpu.events_repair;
    repairs += cpu.events_repair;
    repairedMisses += cpu.events_repairedMiss;
    late += atCleanup;
    // Only conditional branches take the checkpoint path. A younger
    // repair can be canceled. Count its direction miss only at commit.
    branchMiss += cpu.events_repairedMiss;
    if (atCleanup) {
#else
    if (cpu.events_redirect) {
#endif
      if (previousOp == 0x67) ++indirectMiss;
      else if (previousOp == 0x63) ++branchMiss;
      else throw std::runtime_error("unexpected redirect class");
    }
#ifndef D7_STACK_ONLY
    targetHits += cpu.events_btbHit;
    wrongTargets += cpu.events_btbWrong;
#endif
#ifdef D7_RAS
    rasHit += cpu.events_rasHit;
    rasWrong += cpu.events_rasWrong;
#endif
#endif
    allocations += cpu.events_allocated;
    releases += cpu.events_freed;
    if (recovering && slots[0].valid) {
      recoveryBubbles += cycle - recovering - 1;
      ++recoveries;
      recovering = 0;
    }
#ifdef CONTROL
    // Keep the same retirement-to-retirement endpoints even for early
    // recovery. The raw redirect count includes canceled speculative paths.
    retiredMisses += cpu.control_retiringMiss;
    if (cpu.control_retiringMiss) recovering = cycle;
    excessReady += cpu.control_excessReady;
    imbalanced += cpu.control_imbalanced;
#ifdef UNIFIED
    sameBank += cpu.control_sameBank;
    if (cpu.control_imbalanced && !cpu.control_sameBank)
      throw std::runtime_error("idle issue port with two eligible operations");
#endif
#elif defined(D7_CHECKPOINT)
    if (cpu.events_repairedMiss) recovering = cycle;
    if (atCleanup) recovering = cycle - 1;
#elif defined(REGISTERED_RECOVERY)
    // Cleanup redirects fetch one cycle after the branch retired. Include
    // that empty cycle in the retirement-to-retirement bubble count.
    if (cpu.events_redirect) recovering = cycle - 1;
#else
    if (cpu.events_redirect) recovering = cycle;
#endif
    if (execution.is_open()) {
      const uint32_t pcs[] = {cpu.events_issuePc_0, cpu.events_issuePc_1
#if ISSUE_WIDTH == 4
        , cpu.events_issuePc_2, cpu.events_issuePc_3
#endif
      };
      execution << std::dec << cycle << ' ' << unsigned(cpu.events_occupiedRows)
                << ' ' << unsigned(cpu.events_pending) << ' ' << unsigned(cpu.events_issueMask) << ' ';
      for (unsigned i = 0; i < ISSUE_WIDTH; ++i) {
        if (cpu.events_issueMask & (1u << i)) execution << std::hex << pcs[i];
        else execution << '-';
        if (i + 1 != ISSUE_WIDTH) execution << ',';
      }
      execution << std::dec << ' ' << unsigned(cpu.events_allocated) << ' ' << unsigned(cpu.events_freed)
                << ' ' << unsigned(cpu.events_bypass) << ' '
                << (!cpu.io_mem_valid ? "-" : transfer ? "ack" : "wait")
                << ' ' << unsigned(cpu.events_forwarded) << ' ' << unsigned(cpu.events_redirect) << ' ';
      for (const auto& slot : slots)
        if (slot.valid) execution << std::hex << slot.pc << ',';
      if (!slots[0].valid) execution << '-';
#ifdef D7_AHEAD
      execution << ' ' << std::hex << cpu.io_fetchPc << std::dec << ' '
                << unsigned(cpu.events_earlyParked) << ' ' << unsigned(cpu.events_earlyUsed);
#ifdef D7_CHECKPOINT
      execution << ' ' << unsigned(cpu.events_repair) << ' ' << unsigned(cpu.events_repairedMiss)
                << ' ' << unsigned(cpu.events_surviving);
#endif
#endif
#ifdef D7_LSU
      // Each port exports eligible, older, disjoint, covering, success,
      // from most to least significant bit. Drop the six retirement bits.
      execution << std::dec << ' ' << (ramState >> 6)
#ifdef D7_TWO_LOADS
                << ' ' << second
#else
                << " 0"
#endif
                << ' ' << (transfer && cpu.io_mem_mask != 0)
                << ' ' << unsigned(cpu.events_blockedRob);
#ifdef D7_TWO_LOADS
      // Sample RR, one clock after a partial store grant. Cleanup can
      // still discard the instruction before either half is collected.
      const auto *root = cpu.rootp;
      unsigned addrParts = 0, dataParts = 0;
#ifdef D7_PACKED
      for (auto part : {root->RiscvSpeculative__DOT__watchRamParts_0,
                        root->RiscvSpeculative__DOT__watchRamParts_1,
                        root->RiscvSpeculative__DOT__watchRamParts_2,
                        root->RiscvSpeculative__DOT__watchRamParts_3}) {
#else
      for (auto part : {root->RiscvSpeculative__DOT__read_fragment,
                        root->RiscvSpeculative__DOT__read_1_fragment,
                        root->RiscvSpeculative__DOT__read_2_fragment,
                        root->RiscvSpeculative__DOT__read_3_fragment}) {
#endif
        if (part == 3) throw std::runtime_error("both halves on a fragment grant");
        addrParts += part == 1;
        dataParts += part == 2;
      }
      execution << ' ' << addrParts << ' ' << dataParts;
#ifdef D7_SPARE_READ
      execution << ' ' << unsigned(root->RiscvSpeculative__DOT__movedRead);
#endif
#ifdef D7_LOAD_RETRY
#ifdef D7_PACKED
      // EX rejects all previous grants when one consumer would read
      // unvalidated data. Preserve the failed attempts in the raw trace.
      const unsigned canceled = root->RiscvSpeculative__DOT__retry ?
        root->RiscvSpeculative__DOT__exValid_0 |
        (root->RiscvSpeculative__DOT__exValid_1 << 1) |
        (root->RiscvSpeculative__DOT__exValid_2 << 2) |
        (root->RiscvSpeculative__DOT__exValid_3 << 3) : 0;
      execution << ' ' << canceled;
#else
      // RR vetoes the provisional consumer selected one clock earlier.
      execution << ' ' << unsigned(root->RiscvSpeculative__DOT__watchRamRetry);
#endif
#endif
#endif
#endif
#ifdef PRODUCT_WINDOW_TRACE
      observeWindow(execution, cpu);
#endif
      execution << '\n';
    }
#endif
#ifdef D7_INDEXED
    // Only the commit edge counts, including delayed memory completions.
    bool folded = cpu.rootp->RiscvSpeculative__DOT__indexedRetired;
#endif
    unsigned n = 0;
    for (const auto& s : slots) {
      if (!s.valid) break;
      if (events.is_open()) events << std::dec << cycle << ' ' << n << ' ' << std::hex
        << s.pc << ' ' << s.inst << ' ' << s.rd << ' ' << (s.rd ? s.data : 0) << '\n';
      unsigned opcode = s.inst & 0x7f;
#ifdef D7_INDEXED
      if (opcode == 3) {
        const uint32_t d = previousInst >> 7 & 31;
        const bool eligible = (previousInst & 0xfe00707f) == 0x33 &&
            (previousInst >> 15 & 31) && (previousInst >> 20 & 31) && d && s.rd &&
            previousPC + 4 == s.pc && (s.inst >> 15 & 31) == d && !(s.inst >> 20);
        if (folded && !eligible) throw std::runtime_error("unexpected indexed retirement");
        eligibleLoads += eligible;
        indexedLoads += folded;
        folded = false;
      }
      previousInst = s.inst;
      previousPC = s.pc;
#endif
#ifdef D7_FUSION
      // The core asserts the equivalence in BOTH directions. A single
      // commit group never crosses rows and every eligible pair within
      // one row commits together. Never infer fusion across cycles.
      if (n && (s.inst & 0x707f) == 0x67) {
        const auto& u = slots[n - 1];
        const unsigned link = u.inst >> 7 & 31, op = u.inst & 127;
        if ((op == 0x17 || op == 0x37) && (link == 1 || link == 5) &&
            u.pc + 4 == s.pc && s.rd == link && (s.inst >> 15 & 31) == link)
          ++fusedCalls;
      }
#endif
#ifdef D7_BTB
      previousOp = opcode;
      if (opcode == 0x67) {
        ++indirects;
        const auto rs = (s.inst >> 15) & 31;
        if ((rs == 1 || rs == 5) && !(s.inst >> 20) && !s.rd) {
          ++returns;
#ifndef D7_STACK_ONLY
          returnHits += cpu.events_btbHit;
          returnWrong += cpu.events_btbWrong;
#endif
        }
      }
#endif
      branches += opcode == 0x63;
      taken += opcode == 0x63 && s.taken;
      jumps += opcode == 0x6f || opcode == 0x67;
      loads += opcode == 0x03;
      stores += opcode == 0x23;
#ifdef D7_LSU
      const unsigned bank = (ramState & 3) + n;
      if (bank >= 4) throw std::runtime_error("bad retirement bank");
      const bool saved = (ramState >> (2 + bank)) & 1;
      completed += saved;
      if (saved && opcode != 3) throw std::runtime_error("bad early load");
#endif
      if (bench) {
        const bool memory = opcode == 3 || opcode == 0x23;
#ifdef DEEP_FP
        const bool fpMemory = opcode == 7 || opcode == 0x27;
        if (fpMemory && (!transfer || (opcode == 0x27) != bool(cpu.io_mem_mask)))
          throw std::runtime_error("inconsistent floating-point memory operation");
#endif
        bool internal = false;
#ifdef SPECULATIVE
        internal = opcode == 3 && cpu.events_forwarded;
#endif
        uint32_t address = cpu.io_mem_addr;
#ifdef D7_LSU
        if (saved) {
          internal = true;
#ifdef D7_PACKED
          const auto *root = cpu.rootp;
          const uint32_t addr[] = {root->RiscvSpeculative__DOT__rapid_watchRamAddr_0,
                                   root->RiscvSpeculative__DOT__rapid_watchRamAddr_1,
                                   root->RiscvSpeculative__DOT__rapid_watchRamAddr_2,
                                   root->RiscvSpeculative__DOT__rapid_watchRamAddr_3};
          address = addr[bank];
#else
          address = cpu.rootp->RiscvSpeculative__DOT__rapid_watchRamAddr[bank];
#endif
        }
#endif
        if (memory && !internal && (!cpu.io_mem_valid || (opcode == 0x23) != bool(cpu.io_mem_mask)))
          throw std::runtime_error("missing or inconsistent retired memory operation");
        // Stream each complete architectural record to the comparison driver.
        const uint32_t record[] = {s.pc, s.inst, s.rd, s.rd ? s.data : 0,
          memory ? address : 0, opcode == 0x23 ? unsigned(cpu.io_mem_mask) : 0,
          opcode == 0x23 ? cpu.io_mem_wdata : 0};
        std::cout.write(reinterpret_cast<const char*>(record), sizeof(record));
#ifdef DEEP_FP
        // A terminal is the last valid lane. Suppress its sideband on older
        // integer retirements sharing this edge. Preserve f0 writes explicitly.
        const bool fp = fpMemory || opcode == 0x43 || opcode == 0x47 || opcode == 0x4b ||
                        opcode == 0x4f || opcode == 0x53 || opcode == 0x73;
        if (fp && !cpu.trace_commit) throw std::runtime_error("missing FP retirement");
        const uint64_t fd = fp && cpu.trace_write ? cpu.trace_data : 0;
        const uint32_t extra[] = {fpMemory ? cpu.io_mem_addr : 0,
          opcode == 0x27 ? cpu.io_mem_wdata : 0, opcode == 0x27 && cpu.wide ? cpu.highOut : 0,
          fp ? unsigned(cpu.trace_fcsr) | (unsigned(cpu.trace_write) << 8) : 0,
          uint32_t(fd), uint32_t(fd >> 32)};
        std::cout.write(reinterpret_cast<const char*>(extra), sizeof(extra));
#endif
        if (ISSUE_WIDTH == 1) {
          replay.access(s.pc, true);
          if (memory) replay.access(address, false);
        }
      }
      ++n;
      if (done && (s.inst & 0x7f) == 0x23) break;
    }
#ifdef D7_INDEXED
    if (folded) throw std::runtime_error("indexed retirement without load");
#endif
    if (cadence.is_open()) {
      cadence << cycle << ' ' << unsigned(cpu.io_issued) << ' ' << n << ' '
              << unsigned(cpu.io_block) << ' ' << (transfer ? "ack" : cpu.io_mem_valid ? "wait" : "-");
#ifdef SPECULATIVE
      cadence << ' ' << unsigned(cpu.events_occupiedRows) << ' ' << unsigned(cpu.events_pending)
              << ' ' << unsigned(cpu.events_blockedRob) << ' ' << unsigned(cpu.events_blockedPrf)
              << ' ' << unsigned(cpu.events_contention) << ' ' << unsigned(cpu.events_redirect);
#endif
      cadence << '\n';
    }
    retired += n;
    pairs += n == 2;
    ++groups.at(n);
    blocks.at(cpu.io_block)++;
    const auto addr = cpu.io_mem_addr;
    bool finish = false;
    if (transfer && cpu.io_mem_mask) {
      for (unsigned byte = 0; byte < 4; ++byte)
        if (cpu.io_mem_mask & (1 << byte)) {
          uint8_t value = cpu.io_mem_wdata >> (8 * byte);
          if (!bench) ram.write8(addr + byte, value);
          else if (addr + byte - base < size) bytes[addr + byte - base] = value;
        }
#ifdef DEEP_FP
      if (cpu.wide) {
        if (!bench) ram.write32(addr + 4, cpu.highOut);
        else for (unsigned j = 0; j < 4; ++j) bytes[addr - base + 4 + j] = cpu.highOut >> (8*j);
      }
#endif
      finish = addr == symbols.tohost && read32(addr) != 0;
    }
    edge();
    if (finish) {
      if (bench) {
        if (!std::cout.flush()) throw std::runtime_error("retirement stream failed");
        out << "result=" << read32(addr) << " branches=" << branches << " taken=" << taken
            << " jumps=" << jumps << " loads=" << loads << " stores=" << stores
            << " full=" << blocks[0] << " refill=" << blocks[1] << " wait=" << blocks[8]
            << " stop=" << blocks[9];
        for (unsigned i = 0; i < groups.size(); ++i) out << " group" << i << "=" << groups[i];
        if (ISSUE_WIDTH == 1) replay.report(out);
        out << " ";
      } else {
        if (read32(addr) != 1) throw std::runtime_error("failure reported to tohost");
        ram.dumpSignature(symbols.begin_signature, symbols.end_signature, signature);
      }
#ifdef REORDER
      out << "outOfOrder=" << outOfOrder << " ";
#endif
#ifdef SPECULATIVE
#ifdef CONTROL
      out << "excessReady=" << excessReady << " imbalanced=" << imbalanced
          << " sameBank=" << sameBank << " retiredMisses=" << retiredMisses << ' ';
#endif
#ifdef PRODUCT_PAIR
      out << "linkedGrants=" << linkedGrants << " linkedRetired=" << linkedRetired << ' ';
#endif
#ifdef D7_LSU
#ifdef D7_TWO_LOADS
      out << "offers2=" << offers2 << " served2=" << served2
          << " simultaneous=" << simultaneous << " duringWait=" << independent << ' ';
#endif
      out << "ramEligible=" << eligible << " ramOlder=" << older
          << " ramDisjoint=" << passed << " ramCover=" << covered
          << " ramHit=" << early << " ramCommitted=" << completed << ' ';
#endif
      out << "robFull=" << robFull << " prfFull=" << prfFull << " contention=" << contention
          << " bypass=" << bypass << " memConflict=" << memConflict << " forwarded=" << forwarded
          << " pending=" << pending << " occupiedRows=" << occupied << " issued=" << issued
          << " peakIssue=" << peakIssue << " predictedTaken=" << predictedTaken
          << " recoveryBubbles=" << recoveryBubbles << " recoveries=" << recoveries
          << " allocations=" << allocations << " releases=" << releases << ' ';
#endif
#ifdef REGISTERED_RECOVERY
#ifdef D7_INDEXED
      out << "fetchEdges=" << fetchEdges << " eligibleLoads=" << eligibleLoads
          << " indexedLoads=" << indexedLoads << " macros=" << retired - indexedLoads << ' ';
#else
      if (trackCalls)
        out << "fetchEdges=" << fetchEdges << " fusedCalls=" << fusedCalls
            << " macros=" << retired - fusedCalls << ' ';
#endif
#endif
#ifdef D7_BTB
#ifdef D7_AHEAD
      out << "parked=" << parkedCycles << " earlyUsed=" << correctFetch
          << " earlyWrong=" << wrongFetch << ' ';
      for (unsigned i = 0; i < 5; ++i) out << "controlIssue" << i << '=' << branchLanes[i] << ' ';
#endif
#ifdef D7_CHECKPOINT
      if (repairedMisses > repairs || repairs + late != blocks[7] ||
          repairedMisses + late != recoveries)
        throw std::runtime_error("checkpoint event conservation");
      out << "repairs=" << repairs << " repairedMisses=" << repairedMisses
          << " late=" << late << " retiredMisses=" << (repairedMisses + late) << ' ';
      const auto expectedMisses = repairedMisses + late;
#else
      const auto expectedMisses = blocks[7];
#endif
      if (wrongTargets > targetHits || targetHits + rasHit > indirects ||
          rasWrong > rasHit || returnHits + rasHit > returns ||
          indirectMiss != indirects - targetHits + wrongTargets - rasHit + rasWrong ||
          indirectMiss + branchMiss != expectedMisses)
        throw std::runtime_error("BTB event conservation");
#ifdef D7_RAS
      out << "rasHit=" << rasHit << " rasWrong=" << rasWrong << ' ';
#endif
      out << "jalr=" << indirects << " btbHit=" << targetHits << " btbWrong=" << wrongTargets
          << " jalrMiss=" << indirectMiss << " branchMiss=" << branchMiss
          << " returns=" << returns << " returnHit=" << returnHits << " returnWrong=" << returnWrong << ' ';
#endif
#ifdef D7_BLOCKS
      observations.report(out);
#endif
#ifdef DEEP_FP
      out << "fpLaunch=" << launches << " peakConsecutive=" << peak << " fpBypass=" << bypasses
          << " fpCancel=" << cancels << " fpWrites=" << fpWrites << ' ';
#endif
      out << "cycles=" << cycle << " retired=" << retired << " pairs=" << pairs
          << " raw=" << blocks[2] << " waw=" << blocks[3] << " port=" << blocks[4]
          << " control=" << blocks[5] << " loadUse=" << blocks[6]
          << " redirects=" << blocks[7] << '\n';
      cpu.final();
      return 0;
    }
  }
  throw std::runtime_error("tohost timeout");
} catch (const std::exception& e) {
  std::cerr << e.what() << '\n';
  return 1;
}
