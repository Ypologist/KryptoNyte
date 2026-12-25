// RV32I architectural trace study. No wrong-path probes or training delays.
// Run once per image. Read the seven little-endian words emitted by issue_sim.
#include <algorithm>
#include <array>
#include <cstdint>
#include <fstream>
#include <iostream>
#include <map>
#include <stdexcept>
#include <string>
#include <vector>

using U = uint32_t;
using Count = uint64_t;
constexpr U sizes[] = {8, 16, 32, 64, 128, 256, 512, 1024};
constexpr const char *classes[] = {"conditional", "jal", "indirect", "return"};
struct Record { U pc, insn, rd, value, address, mask, store; };
static_assert(sizeof(Record) == 28);
void check(bool ok, const char *what) {
  if (!ok) throw std::runtime_error(what);
}
U sext(U value, U bits) {
  U sign = 1u << (bits - 1);
  return (value ^ sign) - sign;
}
bool link(U r) { return r == 1 || r == 5; }

struct Site {
  U pc, kind, word;
  Count calls = 0, taken = 0;
  std::map<U, Count> targets;
};
struct Access { U pc, target; };
struct Entry { U tag = 0, target = 0; bool valid = false; };
struct Table {
  U capacity, ways;
  std::vector<Entry> tags;
  Count hit = 0, correct = 0, cold = 0, cap = 0, conflict = 0;
  Table(U entries, U w) : capacity(entries), ways(w), tags(entries) {}
  void clearCounts() { hit = correct = cold = cap = conflict = 0; }
  void probe(Access a, int distance) {
    U set = (a.pc >> 2) & ((capacity / ways) - 1);
    Entry *first = &tags[set * ways];
    U old = 0;
    while (old < ways && (!first[old].valid || first[old].tag != a.pc)) ++old;
    if (old < ways) {
      ++hit;
      correct += first[old].target == a.target;
    } else if (distance < 0) ++cold;
    else if (U(distance) >= capacity) ++cap;
    else ++conflict;
    if (ways == 2 && old != 0) first[1] = first[0];
    first[0] = {a.pc, a.target, true};
  }
};

// Reuse distance is the number of distinct intervening PCs in this access
// stream. A fully associative LRU table of N entries hits iff 0 <= d < N.
void sweep(const char *scope, const std::vector<Access>& accesses,
           std::ostream& out, std::ostream& reuse) {
  std::vector<Table> tables;
  for (U n : sizes) for (U ways : {1u, 2u}) tables.emplace_back(n, ways);
  std::vector<U> stack;
  for (auto phase : {"cold", "warm"}) {
    for (auto& t : tables) t.clearCounts();
    std::map<int, Count> hist;
    for (auto a : accesses) {
      auto it = std::find(stack.begin(), stack.end(), a.pc);
      int d = it == stack.end() ? -1 : int(it - stack.begin());
      if (d < 0) stack.push_back(a.pc);
      if (d != 0) {
        std::move_backward(stack.begin(), stack.begin() + (d < 0 ? stack.size() - 1 : d),
                           stack.begin() + (d < 0 ? stack.size() : d + 1));
        stack[0] = a.pc;
      }
      ++hist[d];
      for (auto& t : tables) t.probe(a, d);
    }
    for (auto [d,n] : hist) reuse << scope << ',' << phase << ',' << d << ',' << n << '\n';
    for (auto& t : tables) {
      check(t.hit + t.cold + t.cap + t.conflict == accesses.size(), "miss classification");
      out << scope << ',' << phase << ',' << t.capacity << ',' << t.ways << ','
          << accesses.size() << ',' << t.hit << ',' << t.correct << ',' << t.hit-t.correct
          << ',' << t.cold << ',' << t.cap << ',' << t.conflict << '\n';
    }
  }
}

struct Ras {
  U depth;
  std::vector<U> values;
  Count returns = 0, empty = 0, correct = 0;
  explicit Ras(U n) : depth(n) {}
  void visit(U pc, U d, U s, bool indirect, bool ret, U target) {
    if (ret) {
      ++returns;
      if (values.empty()) ++empty;
      else correct += values.back() == target;
    }
    if (indirect && link(s) && s != d && !values.empty()) values.pop_back();
    if (link(d)) {
      if (values.size() == depth) values.erase(values.begin());
      values.push_back(pc + 4);
    }
  }
};

int main(int argc, char **argv) {
  check(argc == 3, "usage: btb_profile retire.raw out-directory");
  std::vector<char> buffer(4 << 20);
  std::ifstream in;
  in.rdbuf()->pubsetbuf(buffer.data(), buffer.size());
  in.open(argv[1], std::ios::binary);
  const std::string dir = std::string(argv[2]) + "/";
  std::ofstream sites(dir+"sites.csv"), sweepOut(dir+"sweep.csv"), reuse(dir+"reuse.csv"),
                rasOut(dir+"ras.csv"), indirects(dir+"jalr.txt");
  check(in && sites && sweepOut && reuse && rasOut && indirects, "open trace or output");
  sites << "pc,kind,word,count,taken,targets,dominant\n";
  sweepOut << "scope,phase,entries,ways,accesses,hits,correct,wrong_target,cold,capacity,conflict\n";
  reuse << "scope,phase,distance,count\n";
  rasOut << "depth,returns,empty,correct\n";
  std::map<U, Site> stats;
  std::vector<Access> taken, jalrs;
  std::array<Ras,4> stacks{Ras(4),Ras(8),Ras(16),Ras(32)};
  U regs[32]{}, next = 0x80000000u;
  Count retired = 0;
  Record r;
  while (in.read(reinterpret_cast<char*>(&r), sizeof r)) {
    check(next == r.pc && !(r.pc & 3) && r.rd < 32, "trace path");
    ++retired;
    const U pc = r.pc, w = r.insn, op = w & 127, d = (w >> 7) & 31,
            s = (w >> 15) & 31, f = (w >> 12) & 7;
    next = pc + 4;
    if (op == 99 || op == 111 || op == 103) {
      U target;
      const bool ret = op == 103 && !d && link(s) && !(w >> 20);
      const U kind = op == 99 ? 0 : op == 111 ? 1 : ret ? 3 : 2;
      bool take = true;
      if (op == 99) {
        const U a = regs[s], b = regs[(w >> 20) & 31];
        check(f != 2 && f != 3, "illegal conditional");
        bool cmp = f < 2 ? a == b : f < 6 ? int32_t(a) < int32_t(b) : a < b;
        take = cmp != bool(f & 1);
        target = pc + sext(((w >> 31) << 12) | (((w >> 7) & 1) << 11) |
                           (((w >> 25) & 63) << 5) | (((w >> 8) & 15) << 1), 13);
      } else {
        if (op == 111) {
          target = pc + sext(((w >> 31) << 20) | (w & 0xff000) |
                             (((w >> 20) & 1) << 11) | (((w >> 21) & 1023) << 1), 21);
        } else {
          check(f == 0, "illegal JALR");
          target = (regs[s] + sext(w >> 20, 12)) & ~1u;
          jalrs.push_back({pc, target});
          indirects << std::hex << pc << ' ' << target << '\n';
        }
        for (auto& ras : stacks) ras.visit(pc, d, s, op == 103, ret, target);
      }
      if (take) {
        check(!(target & 3), "misaligned retirement");
        next = target;
        taken.push_back({pc, target});
      }
      Site& site = stats[pc];
      check(!site.calls || site.word == w, "changed code");
      site.pc = pc; site.kind = kind; site.word = w;
      ++site.calls; site.taken += take; ++site.targets[target];
    }
    if (r.rd) regs[r.rd] = r.value;
  }
  check(retired && in.eof() && !in.gcount() && (r.insn & 127) == 35, "incomplete trace");
  for (auto& [pc, site] : stats) {
    Count best = 0;
    for (auto [address, n] : site.targets) best = std::max(best,n);
    sites << pc << ',' << classes[site.kind] << ',' << site.word << ',' << site.calls << ','
          << site.taken << ',' << site.targets.size() << ',' << best << '\n';
  }
  for (auto& ras : stacks)
    rasOut << ras.depth << ',' << ras.returns << ',' << ras.empty << ',' << ras.correct << '\n';
  sweep("jalr", jalrs, sweepOut, reuse);
  sweep("taken", taken, sweepOut, reuse);
  check(sites.flush() && sweepOut.flush() && reuse.flush() && rasOut.flush() &&
        indirects.flush(), "write report");
  std::cout << retired << ' ' << taken.size() << ' ' << jalrs.size() << '\n';
}
