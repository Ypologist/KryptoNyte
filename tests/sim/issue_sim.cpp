// Licensed under the Solderpad Hardware License v 2.1
// Direct memory adapter for KryptoNyte's existing ELF and signature utilities.
#include "VScalar.h"
#include "elf_loader.h"
#include <array>
#include <fstream>
#include <iostream>
#include <stdexcept>
#include <string>

struct Slot {
  bool valid;
  uint32_t pc, inst, rd, data;
  bool taken;
};
#define SLOT(i) Slot{bool(cpu.io_retire_##i##_valid), cpu.io_retire_##i##_pc, \
  cpu.io_retire_##i##_inst, cpu.io_retire_##i##_rd, cpu.io_retire_##i##_data, \
  bool(cpu.io_retire_##i##_taken)}
#define FETCH(i) cpu.io_fetch_##i##_inst = ram.read32(cpu.io_fetchPc + 4*i); \
  cpu.io_fetch_##i##_error = false

int main(int argc, char** argv) try {
  std::string elf, signature, trace, log;
  uint64_t limit = 1000000;
  for (int i = 1; i < argc; ++i) {
    std::string key(argv[i]);
    if (++i == argc) throw std::runtime_error("missing value for " + key);
    if (key == "--elf") elf = argv[i];
    else if (key == "--signature") signature = argv[i];
    else if (key == "--trace") trace = argv[i];
    else if (key == "--log") log = argv[i];
    else if (key == "--max-cycles") limit = std::stoull(argv[i]);
    else throw std::runtime_error("unknown option " + key);
  }
  if (elf.empty() || signature.empty()) throw std::runtime_error("need --elf and --signature");
  Memory ram(0x80000000, 0x08000000);
  ElfSymbols symbols;
  loadElfIntoMemory(elf, ram, symbols);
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
  auto edge = [&]() {
    cpu.clock = 1;
    cpu.eval();
    cpu.clock = 0;
    cpu.eval();
  };
  cpu.clock = 0;
  cpu.reset = 1;
  cpu.io_mem_ready = true;
  cpu.io_mem_error = false;
  edge();
  edge();
  cpu.reset = 0;
  uint64_t retired = 0, pairs = 0;
  std::array<uint64_t, 10> blocks{};
  for (uint64_t cycle = 1; cycle <= limit; ++cycle) {
    FETCH(0);
#if ISSUE_WIDTH > 1
    FETCH(1);
#endif
#if ISSUE_WIDTH > 2
    FETCH(2);
#endif
#if ISSUE_WIDTH > 3
    FETCH(3);
#endif
    cpu.io_mem_rdata = ram.read32(cpu.io_mem_addr);
    cpu.eval();
    if (cpu.io_halted) {
      std::cerr << "trap cause=" << unsigned(cpu.io_trap_cause) << std::hex
                << " pc=" << cpu.io_trap_pc << " tval=" << cpu.io_trap_tval << "\n";
      return 2;
    }
    // End the measurement at the tohost store, even with a younger
    // instruction retiring on the same edge.
    const bool done = cpu.io_mem_valid && cpu.io_mem_addr == symbols.tohost &&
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
    unsigned n = 0;
    for (const auto& s : slots) {
      if (!s.valid) break;
      if (events.is_open()) events << std::dec << cycle << ' ' << n << ' ' << std::hex
        << s.pc << ' ' << s.inst << ' ' << s.rd << ' ' << (s.rd ? s.data : 0) << '\n';
      ++n;
      if (done && (s.inst & 0x7f) == 0x23) break;
    }
    retired += n;
    pairs += n == 2;
    blocks.at(cpu.io_block)++;
    const auto addr = cpu.io_mem_addr;
    bool finish = false;
    if (cpu.io_mem_valid && cpu.io_mem_mask) {
      for (unsigned byte = 0; byte < 4; ++byte)
        if (cpu.io_mem_mask & (1 << byte))
          ram.write8(addr + byte, cpu.io_mem_wdata >> (8 * byte));
      finish = addr == symbols.tohost && ram.read32(addr) != 0;
    }
    edge();
    if (finish) {
      if (ram.read32(addr) != 1) throw std::runtime_error("failure reported to tohost");
      ram.dumpSignature(symbols.begin_signature, symbols.end_signature, signature);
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
