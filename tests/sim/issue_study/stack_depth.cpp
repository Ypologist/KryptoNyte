// One verified little-endian seven-word stream. Model retirement actions
// only. Link-register hint depth can differ from a source-level call graph.
#include <array>
#include <cstdint>
#include <iostream>
#include <stdexcept>
#include <vector>

using Word = uint32_t;
struct Record { Word pc, inst, rd, value, addr, mask, data; };
static_assert(sizeof(Record) == 28);
struct Bucket {
  uint64_t instructions{}, pushes{}, pops{}, replaces{}, returns{}, correct{};
  uint64_t overflow8{}, empty8{}, correct8{};
};

bool link(Word n) { return n == 1 || n == 5; }

int main() {
  std::ios::sync_with_stdio(false);
  std::vector<Word> logical, bounded;
  std::vector<Bucket> counts(1);
  std::array<Record, 8192> chunk;
  Word expected = 0, expected8 = 0;
  size_t origin = 0;
  bool valid8 = false;
  bool checkNext = false;
  do {
    std::cin.read(reinterpret_cast<char *>(chunk.data()), sizeof(chunk));
    if (std::cin.gcount() % sizeof(Record)) throw std::runtime_error("partial record");
    for (size_t i = 0; i < std::cin.gcount() / sizeof(Record); ++i) {
      const Record &r = chunk[i];
      if (checkNext) {
        auto &prior = counts[origin];
        prior.correct += origin && expected == r.pc;
        prior.correct8 += valid8 && expected8 == r.pc;
      }
      checkNext = false;
      Bucket &b = counts[logical.size()];
      ++b.instructions;
      const Word op = r.inst & 127;
      if (op != 103 && op != 111) continue;
      const Word rd = (r.inst >> 7) & 31, rs = (r.inst >> 15) & 31;
      const bool push = link(rd), pop = op == 103 && link(rs) && rs != rd;
      if (pop && !rd && !(r.inst >> 20)) {
        // Compare to the very next PC, independently of the profile's
        // register reconstruction. The observer never writes a return target.
        ++b.returns;
        checkNext = true;
        origin = logical.size();
        if (origin) expected = logical.back();
        valid8 = !bounded.empty();
        if (valid8) expected8 = bounded.back();
        else ++b.empty8;
      }
      b.replaces += pop && push;
      if (pop) {
        ++b.pops;
        if (!logical.empty()) logical.pop_back();
        if (!bounded.empty()) bounded.pop_back();
      }
      if (push) {
        ++b.pushes;
        logical.push_back(r.pc + 4);
        if (bounded.size() == 8) {
          ++b.overflow8;
          bounded.erase(bounded.begin());
        }
        bounded.push_back(r.pc + 4);
        if (logical.size() == counts.size()) counts.emplace_back();
      }
    }
  } while (std::cin);
  if (!std::cin.eof() || checkNext) throw std::runtime_error("incomplete trace");
  std::cout << "depth,instructions,pushes,pops,replaces,returns,correct,overflow8,empty8,correct8\n";
  for (size_t n = 0; n < counts.size(); ++n) {
    const auto &b = counts[n];
    std::cout << n << ',' << b.instructions << ',' << b.pushes << ',' << b.pops
              << ',' << b.replaces << ',' << b.returns << ',' << b.correct << ','
              << b.overflow8 << ',' << b.empty8 << ',' << b.correct8 << '\n';
  }
}
