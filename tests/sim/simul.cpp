// Licensed under the Solderpad Hardware License v 2.1
// Tagged direct memory, using the Chapter 19 issue_sim.cpp record format.
#include "VSimul.h"
#ifdef SIMUL_ACTIVITY
#include "capture.h"
#endif
#include "elf_loader.h"
#include <openssl/evp.h>
#include <algorithm>
#include <array>
#include <filesystem>
#include <fstream>
#include <iomanip>
#include <iostream>
#include <stdexcept>
#include <vector>

namespace {
constexpr uint32_t base = 0x80000000, size = 4 * 1024 * 1024;
struct Hart {
  Memory ram{base, 0x08000000};
  ElfSymbols symbols;
  std::vector<uint8_t> image;
  std::ofstream trace;
  EVP_MD_CTX* sha = EVP_MD_CTX_new();
  uint64_t retired = 0, cycles = 0, issued = 0, denied = 0, fetchWait = 0, commitWait = 0;
  uint64_t full = 0, redirects = 0, waits = 0, loads = 0, stores = 0, branches = 0;
  uint64_t gap = 0, longestGap = 0;
  uint32_t result = 0;
  ~Hart() { EVP_MD_CTX_free(sha); }

  void init(const std::string& name, bool bench, const std::string& path) {
    if (!sha || !EVP_DigestInit_ex(sha, EVP_sha256(), nullptr)) throw std::runtime_error("SHA init");
    if (bench) {
      std::ifstream in(name, std::ios::binary | std::ios::ate);
      auto length = in.tellg();
      if (!in || length <= 0 || length > size || !symbols.tohost)
        throw std::runtime_error("bad benchmark or tohost: " + name);
      image.resize(size);
      if (!in.seekg(0).read(reinterpret_cast<char*>(image.data()), length))
        throw std::runtime_error("short read");
    } else {
      loadElfIntoMemory(name, ram, symbols);
      trace.exceptions(std::ios::badbit | std::ios::failbit);
      trace.open(path + ".trace");
      trace << "cycle slot pc inst rd data\n";
    }
  }
  uint32_t read(uint32_t a) const {
    if (image.empty()) return ram.read32(a);
    uint32_t off = a - base, w = 0;
    if (off >= size) return 0;
    for (unsigned j = 0; j < 4 && off+j < size; ++j)
      w |= uint32_t(image[off+j]) << (8*j);
    return w;
  }
  void store(uint32_t a, unsigned mask, uint32_t data) {
    for (unsigned j = 0; j < 4; ++j) if (mask & (1u << j)) {
      uint8_t byte = data >> (8*j);
      if (image.empty()) ram.write8(a+j, byte);
      else if (a+j-base < size) image[a+j-base] = byte;
      else throw std::runtime_error("benchmark store outside hart scratchpad");
    }
  }
  void report(std::ostream& f, int h) {
    unsigned length;
    unsigned char digest[EVP_MAX_MD_SIZE];
    if (!EVP_DigestFinal_ex(sha, digest, &length) || length != 32) throw std::runtime_error("SHA result");
    f << "hart=" << h << " cycles=" << cycles << " retired=" << retired << " result=" << result
      << " issued=" << issued << " denied=" << denied << " fetchWait=" << fetchWait
      << " commitWait=" << commitWait << " robFull=" << full << " redirects=" << redirects
      << " waits=" << waits << " loads=" << loads << " stores=" << stores
      << " branches=" << branches << " longestGap=" << longestGap << " trace=";
    for (unsigned i = 0; i < length; ++i) f << std::hex << std::setw(2) << std::setfill('0') << unsigned(digest[i]);
    f << std::dec << "\n";
  }
};
struct Slot { uint32_t valid, pc, inst, rd, data; };
#define SLOT(i) Slot{cpu.io_retire_##i##_valid,cpu.io_retire_##i##_pc,cpu.io_retire_##i##_inst, \
                     cpu.io_retire_##i##_rd,cpu.io_retire_##i##_data}
#define FETCH(i) cpu.io_fetch_##i##_inst = fetch.read(cpu.io_fetchPc + 4*i); cpu.io_fetch_##i##_error = 0
#define MASK(field) cpu.threads_##field##_0
#if HARTS == 4
#define VECTOR(field) MASK(field),cpu.threads_##field##_1,cpu.threads_##field##_2,cpu.threads_##field##_3
#elif HARTS == 2
#define VECTOR(field) MASK(field),cpu.threads_##field##_1
#else
#define VECTOR(field) MASK(field)
#endif
}

int main(int argc, char** argv) try {
  std::string out, events;
  std::array<Hart,HARTS> harts;
  std::vector<std::string> names;
  bool bench = false;
  uint64_t limit = 2000000;
  unsigned maxWait = 0;
  for (int a = 1; a < argc; ++a) {
    std::string key(argv[a]);
    if (++a == argc) throw std::runtime_error("missing value");
    if (key == "--bin" || key == "--elf") {
      if (!names.empty() && (key == "--bin") != bench) throw std::runtime_error("mixed memory contracts");
      bench = key == "--bin";
      names.emplace_back(argv[a]);
    } else if (key == "--out") out = argv[a];
    else if (key == "--tohost") harts.at(names.size()-1).symbols.tohost = std::stoul(argv[a], nullptr, 0);
    else if (key == "--wait-cycles") maxWait = std::stoul(argv[a]);
    else if (key == "--events") events = argv[a];
    else if (key == "--max-cycles") limit = std::stoull(argv[a]);
    else throw std::runtime_error("unknown option " + key);
  }
  if (names.empty() || names.size() > HARTS || out.empty()) throw std::runtime_error("need --out and 1..HARTS images");
  std::filesystem::create_directories(out);
  auto file = [&](unsigned h) { return out + "/h" + std::to_string(h); };
  for (unsigned h = 0; h < names.size(); ++h) harts[h].init(names[h], bench, file(h));
  std::ofstream log;
  if (!events.empty()) {
    log.exceptions(std::ios::badbit | std::ios::failbit);
    log.open(events);
    log << "cycle lanes(hart:pc) commitHart memory retirePCs redirects\n";
  }
  VSimul cpu;
  cpu.clock = 0;
  cpu.reset = 1;
  unsigned active = (1u << names.size()) - 1;
  cpu.threads_active = active;
  cpu.io_byteWindow = bench;
  cpu.io_mem_error = false;
  cpu.io_mem_ready = true;
  auto edge = [&]() {
#ifdef SIMUL_ACTIVITY
    sample(cpu);
#endif
    cpu.clock = 1; cpu.eval();
    cpu.clock = 0; cpu.threads_active = active; cpu.eval();
  };
  edge(); edge();
  cpu.reset = 0;
  unsigned delay = maxWait;
  uint64_t mixed = 0, issues = 0, contested = 0, progress = 0, transfers = 0;
  std::array<uint32_t,4> held{};
  bool blocked = false;
  for (uint64_t cycle = 1; cycle <= limit; ++cycle) {
    auto& fetch = harts[cpu.threads_fetchHart];
    FETCH(0); FETCH(1); FETCH(2); FETCH(3);
    unsigned owner = cpu.threads_commitHart;
    auto& hart = harts[owner];
    cpu.io_mem_rdata = hart.read(cpu.io_mem_addr);
    cpu.io_mem_ready = !cpu.io_mem_valid || delay == 0;
    cpu.eval();
    if (cpu.threads_stopped || owner != cpu.threads_commitHart)
      throw std::runtime_error("unhandled trap or unstable owner at cycle " + std::to_string(cycle));
    const bool req = cpu.io_mem_valid, ack = req && cpu.io_mem_ready;
    const uint32_t addr = cpu.io_mem_addr, mask = cpu.io_mem_mask, data = cpu.io_mem_wdata;
    const std::array<uint32_t,4> bus{owner, addr, mask, data};
    if (blocked && (!req || bus != held)) throw std::runtime_error("request or owner changed under wait");
    blocked = req && !ack;
    held = bus;
    if (ack) delay = ++transfers % (uint64_t(maxWait) + 1);
    else if (req) { --delay; ++hart.waits; }
    const unsigned grants[] = {VECTOR(issue)};
    const unsigned denied[] = {VECTOR(denied)};
    unsigned participants = 0, taken = 0, conflicts = 0;
    for (unsigned h = 0; h < HARTS; ++h) {
      unsigned bit = 1u << h;
      if ((taken & grants[h]) || (!(active & bit) && grants[h])) throw std::runtime_error("invalid lane grant");
      participants += grants[h] != 0;
      taken |= grants[h];
      conflicts |= denied[h];
      if (!(active & bit)) continue;
      auto& t = harts[h];
      t.issued += __builtin_popcount(grants[h]);
      t.denied += __builtin_popcount(denied[h]);
      t.fetchWait += !!(cpu.threads_fetchWait & bit);
      t.commitWait += !!(cpu.threads_commitWait & bit);
      t.full += !!(cpu.threads_full & bit);
      t.redirects += !!(cpu.threads_redirect & bit);
      if (++t.gap > 100000) throw std::runtime_error("hart retirement watchdog");
    }
    if ((conflicts & ~taken) || __builtin_popcount(taken) != cpu.io_issued)
      throw std::runtime_error("lost ready lane");
    mixed += participants > 1;
    contested += conflicts != 0;
    issues += cpu.io_issued;
    if (log.is_open()) {
      const uint32_t pcs[] = {cpu.threads_issuePc_0, cpu.threads_issuePc_1, cpu.threads_issuePc_2, cpu.threads_issuePc_3};
      log << cycle << ' ';
      for (unsigned i = 0; i < 4; ++i) {
        if (i) log << ',';
        if (!(taken & (1u << i))) log << '-';
        for (unsigned h = 0; h < HARTS; ++h)
          if (grants[h] & (1u << i)) log << h << ':' << std::hex << pcs[i] << std::dec;
      }
      log << ' ' << owner << ' ' << (ack ? "ack" : req ? "wait" : "-") << ' ';
    }
    const Slot slots[] = {SLOT(0), SLOT(1), SLOT(2), SLOT(3)};
    unsigned count = 0, external = 0;
    for (const auto& s : slots) {
      if (!s.valid) continue;
      if (&s != &slots[count] || !(active & (1u << owner))) throw std::runtime_error("invalid retirement prefix");
      if (log.is_open()) log << std::hex << s.pc << ',' << std::dec;
      uint32_t opcode = s.inst & 127, rdData = s.rd ? s.data : 0;
      bool store = opcode == 35, load = opcode == 3;
      if (store || (load && !cpu.threads_forwarded)) {
        if (!ack || store != bool(mask)) throw std::runtime_error("retired memory operation without matching handshake");
        ++external;
      }
      hart.loads += load; hart.stores += store; hart.branches += opcode == 99;
      if (!bench) hart.trace << std::dec << cycle << ' ' << count << ' ' << std::hex
                            << s.pc << ' ' << s.inst << ' ' << s.rd << ' ' << rdData << '\n';
      const uint32_t record[] = {s.pc, s.inst, s.rd, rdData, (store || load) ? addr : 0,
                                 store ? mask : 0, store ? data : 0};
      if (!EVP_DigestUpdate(hart.sha, record, sizeof(record))) throw std::runtime_error("SHA update");
      ++count;
    }
    if (external != unsigned(ack)) throw std::runtime_error("orphan transfer");
    if (log.is_open()) log << (count ? "" : "-") << ' ' << unsigned(cpu.threads_redirect) << '\n';
    if (count) {
      hart.retired += count;
      hart.longestGap = std::max(hart.longestGap, hart.gap-1);
      hart.gap = 0;
      progress += count;
    }
    if (ack && mask) {
      hart.store(addr, mask, data);
      if (addr == hart.symbols.tohost && hart.read(addr) != 0) {
        hart.cycles = cycle;
        hart.result = hart.read(addr);
        if (!bench) {
          if (hart.result != 1) throw std::runtime_error("ELF reported failure");
          hart.ram.dumpSignature(hart.symbols.begin_signature, hart.symbols.end_signature, file(owner)+".sig");
          hart.trace.close();
        }
        active &= ~(1u << owner);
      }
    }
    edge();
    if (!active) {
      std::ofstream report;
      report.exceptions(std::ios::badbit | std::ios::failbit);
      report.open(out + "/stats.txt");
      report << "cycles=" << cycle << " retired=" << progress << " issued=" << issues << " mixed=" << mixed
             << " contested=" << contested << " transfers=" << transfers << "\n";
      for (unsigned h = 0; h < names.size(); ++h) harts[h].report(report, h);
      report.close();
      cpu.final();
      return 0;
    }
  }
  throw std::runtime_error("tohost timeout");
} catch (const std::exception& e) {
  std::cerr << e.what() << '\n';
  return 1;
}
