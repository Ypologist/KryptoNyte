// Reproduce the textbook Gshare fetch sampling separately from the width sweep.
#include "VRiscvPipelined.h"
#include "cache.h"
#include <fstream>
#include <iostream>
#include <stdexcept>
#include <vector>

int main(int argc, char** argv) {
  if (argc != 4) return 2;
  const auto host = std::stoul(argv[2]);
  const auto limit = std::stoul(argv[3]);
  std::vector<uint8_t> mem(4 * 1024 * 1024);
  std::ifstream binary(argv[1], std::ios::binary | std::ios::ate);
  if (!binary || binary.tellg() <= 0 || binary.tellg() > mem.size()) return 2;
  auto length = binary.tellg();
  if (!binary.seekg(0).read(reinterpret_cast<char*>(mem.data()), length)) return 2;
  auto read = [&](uint32_t addr, unsigned size = 4) {
    uint32_t data = 0;
    for (unsigned i = 0; i < size; ++i) {
      auto index = addr + i - 0x80000000U;
      if (index < mem.size()) data |= uint32_t(mem[index]) << (8 * i);
    }
    return data;
  };
  study::Replay cache;
  VRiscvPipelined cpu;
  cpu.reset = 1;
  cpu.io_imem_inst = 0x13;
  cpu.io_dmem_readData = 0;
  for (int i = 0; i < 10; ++i) {
    cpu.clock = i % 2;
    cpu.eval();
  }
  cpu.reset = 0;
  cpu.clock = 0;
  cpu.eval();
  uint64_t retired = 0;
  for (uint64_t cycle = 1; cycle <= limit; ++cycle) {
    auto pc = cpu.io_imem_addr;
    cpu.io_imem_inst = read(pc);
    cpu.eval();
    if (!cpu.io_isStall && !cpu.io_isFlush) cache.access(pc, true);
    auto addr = cpu.io_dmem_addr;
    auto fn = cpu.io_dmem_funct3;
    unsigned size = 1U << (fn & 3);
    cpu.io_dmem_readData = 0;
    if (cpu.io_dmem_memRead) {
      cache.access(addr, false);
      auto data = read(addr, size);
      if (fn < 2 && (data & (1U << (size * 8 - 1)))) data |= ~0U << (size * 8);
      cpu.io_dmem_readData = data;
    }
    if (cpu.io_dmem_memWrite) {
      cache.access(addr, false);
      for (unsigned i = 0; i < size; ++i)
        mem.at(addr + i - 0x80000000U) = cpu.io_dmem_writeData >> (8 * i);
    }
    retired += cpu.io_instRetired;
    if (cpu.io_dmem_memWrite && addr == host && cpu.io_dmem_writeData) {
      std::cout << "cycles=" << cycle << " retired=" << retired << " result=" << cpu.io_dmem_writeData;
      cache.report(std::cout);
      std::cout << "\n";
      cpu.final();
      return 0;
    }
    cpu.clock = 1;
    cpu.eval();
    cpu.clock = 0;
    cpu.eval();
  }
  throw std::runtime_error("Gshare timeout");
}
