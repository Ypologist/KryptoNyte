// Trace replay only. All cache outcomes are independent of RTL timing.
#pragma once
#include <array>
#include <cstdint>
#include <ostream>
#include <vector>

namespace study {
// Pseudo-LRU tracks which subtree to evict next. Two ways reduce to LRU.
template<unsigned ways>
struct Cache {
  struct Set {
    std::array<uint32_t, ways> lines{};
    unsigned valid = 0, victim = 0;
  };
  std::vector<Set> sets;
  uint64_t misses = 0;

  explicit Cache(unsigned kib) : sets(kib * 1024 / (ways * 32)) {}

  bool miss(uint32_t address) {
    auto line = address / 32;
    auto& set = sets[line % sets.size()];
    unsigned way = 0;
    while (way < set.valid && set.lines[way] != line) ++way;
    const bool absent = way == set.valid;
    if (absent) {
      ++misses;
      if (set.valid < ways) ++set.valid;
      else {
        unsigned node = 0;
        while (node < ways - 1) node = 2 * node + 1 + ((set.victim >> node) & 1);
        way = node - (ways - 1);
      }
      set.lines[way] = line;
    }
    for (unsigned node = way + ways - 1; node != 0;) {
      bool right = (node & 1) == 0;
      node = (node - 1) / 2;
      if (right) set.victim &= ~(1U << node);
      else set.victim |= 1U << node;
    }
    return absent;
  }
};

struct Replay {
  Cache<2> instructions{4}, data{4};
  Cache<8> l2_64{64}, l2_128{128}, l2_256{256};

  void access(uint32_t address, bool fetch) {
    if ((fetch ? instructions : data).miss(address)) {
      l2_64.miss(address);
      l2_128.miss(address);
      l2_256.miss(address);
    }
  }

  void report(std::ostream& out) const {
    out << " imiss=" << instructions.misses << " dmiss=" << data.misses
        << " l64=" << l2_64.misses << " l128=" << l2_128.misses << " l256=" << l2_256.misses;
  }
};
}  // namespace study
