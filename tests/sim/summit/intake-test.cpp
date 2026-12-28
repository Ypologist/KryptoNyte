// Test the shared ten-way decoder independently of physical queue indices.
// Each reference FIFO contains complete records in program order.
#include "VSharedDecode.h"
#include "verilated.h"
#include <algorithm>
#include <array>
#include <cstdint>
#include <cstdlib>
#include <deque>
#include <iostream>
#include <random>

namespace {
using Pair = std::array<unsigned, 2>;
constexpr unsigned depth = 48, admission = 16, width = 10;
struct Item {
  uint64_t pc, target;
  uint32_t raw, tag;
};
struct Test {
  VSharedDecode d;
  std::array<std::deque<Item>, 2> q;
  uint64_t cycles = 0, records = 0, bypass = 0, odd = 0, full = 0, forced = 0, joint = 0, solo = 0;
  uint64_t blocked = 0, isolated = 0, resetLive = 0;
  unsigned credits[2]{}, starts[2]{};

  void require(bool ok, const char *detail, int h = -1, int lane = -1) {
    if (!ok) {
      std::cerr << "edge=" << cycles << " hart=" << h << " lane=" << lane << " failure=" << detail
                << '\n';
      std::exit(1);
    }
  }
  void tick() {
    d.clock = 1;
    d.eval();
    d.clock = 0;
    d.eval();
  }
  void reset() {
    resetLive += !q[0].empty() || !q[1].empty();
    d.clock = 0;
    d.reset = 1;
    d.eval();
    tick();
    d.reset = 0;
    for (auto &a : q)
      a.clear();
  }
  Item item(unsigned h, unsigned i) const {
    const uint64_t id = (cycles * 2 + h) * 32 + i;
    // Standard ADDI x0,x0,imm and C.NOP. The upper half of a compressed
    // fetch word is intentionally nonzero to exercise raw-word retention.
    uint32_t code = (id & 1) ? 0x35100001u : uint32_t(id << 20) | 0x13u;
    return {0x80000000ull + id * 4, 0x180000000ull + id * 8, code, uint32_t(id * 2654435761u)};
  }
  static uint32_t word(uint32_t tag, unsigned n) {
    return n == 0 ? tag : n == 1 ? tag ^ 0x55aa55aau : n == 2 ? ~tag : ((tag >> 11) & 0xfffu);
  }

#define TEN(X, H) X(H, 0) X(H, 1) X(H, 2) X(H, 3) X(H, 4) X(H, 5) X(H, 6) X(H, 7) X(H, 8) X(H, 9)
#define SIXTEEN(X, H)                                                                              \
  TEN(X, H)                                                                                        \
  X(H, 10) X(H, 11) X(H, 12) X(H, 13) X(H, 14) X(H, 15)
#define IN(H, I, K) d.io_port_##H##_in_##I##_##K
#define SET(H, I)                                                                                  \
  {                                                                                                \
    auto a = item(H, I);                                                                           \
    IN(H, I, pc) = a.pc;                                                                           \
    IN(H, I, target) = a.target;                                                                   \
    IN(H, I, raw) = a.raw;                                                                         \
    for (unsigned n = 0; n < 4; n++)                                                               \
      IN(H, I, path_before)[n] = word(a.tag, n);                                                   \
    IN(H, I, path_provider) = (a.tag >> 3) & 7;                                                    \
    IN(H, I, path_alternate) = a.tag & 1;                                                          \
    IN(H, I, path_base) = (a.tag >> 1) & 1;                                                        \
    IN(H, I, path_choice) = (a.tag >> 2) & 1;                                                      \
    IN(H, I, path_tage) = (a.tag >> 6) & 1;                                                        \
    IN(H, I, path_corrected) = (a.tag >> 7) & 1;                                                   \
  }
#define OUT(H, I, K) d.io_port_##H##_decoded_##I##_##K
#define CHECK(H, I)                                                                                \
  if (I < starts[H]) {                                                                             \
    auto a = precise[H] ? item(H, 16) : q[H].at(I);                                                \
    require(OUT(H, I, op_pc) == a.pc && OUT(H, I, op_prediction) == a.target &&                    \
                OUT(H, I, op_raw) == a.raw && OUT(H, I, allowed),                                  \
            "identity", H, I);                                                                     \
    require(OUT(H, I, op_inst) == ((a.raw & 3) == 1 ? 0x13u : a.raw), "expansion", H, I);          \
    if (!precise[H]) {                                                                             \
      for (unsigned n = 0; n < 4; n++)                                                             \
        require(OUT(H, I, path_before)[n] == word(a.tag, n), "history", H, I);                     \
      require(OUT(H, I, path_provider) == ((a.tag >> 3) & 7) &&                                    \
                  OUT(H, I, path_alternate) == (a.tag & 1) &&                                      \
                  OUT(H, I, path_base) == ((a.tag >> 1) & 1) &&                                    \
                  OUT(H, I, path_choice) == ((a.tag >> 2) & 1) &&                                  \
                  OUT(H, I, path_tage) == ((a.tag >> 6) & 1) &&                                    \
                  OUT(H, I, path_corrected) == ((a.tag >> 7) & 1),                                 \
              "direction", H, I);                                                                  \
    }                                                                                              \
    ++records;                                                                                     \
  }

  // A request can be larger than its credit. A consumer can be willing
  // to take more than the grant. Drive only the prefix the protocol allows.
  void edge(Pair ask, Pair want, unsigned prefer, unsigned flush = 0, unsigned force = 0) {
    ++cycles;
    require((flush & force) == force, "precise without flush");
    Pair old{unsigned(q[0].size()), unsigned(q[1].size())}, req{}, amt{}, pop{}, precise{}, have{};
    const unsigned count = old[0] + old[1];
    require(count <= depth, "capacity");
    const unsigned free = std::min(admission, depth - count);
    for (unsigned h = 0; h < 2; h++) {
      precise[h] = (force >> h) & 1;
      if (flush & (1u << h))
        want[h] = ask[h] = 0;
      req[h] = (ask[h] > 0);
    }
    for (unsigned h = 0; h < 2; h++) {
      credits[h] = !req[h] ? 0 : !req[1 - h] ? free : (free + (prefer == h)) / 2;
      amt[h] = std::min(ask[h], credits[h]);
      have[h] = precise[h] ? 1 : old[h] + amt[h];
    }
    for (unsigned h = 0; h < 2; h++) {
      starts[h] = std::min(have[h], width - std::min(width / 2, have[1 - h]));
      pop[h] = std::min(want[h], starts[h]);
      // Appending first models consumption of new arrivals on this edge.
      for (unsigned i = 0; i < amt[h]; ++i)
        q[h].push_back(item(h, i));
      if (pop[h] > old[h])
        bypass += pop[h] - old[h];
      forced += precise[h];
      solo += starts[h] == width;
      isolated += ((flush >> h) & 1) && !(flush & (1u << (1 - h))) && old[1 - h];
    }
    full += count == depth;
    odd += req[0] && req[1] && (free & 1);
    blocked += !pop[0] && !pop[1] && count > 0;
    joint += starts[0] && starts[1];
    d.io_prefer = prefer;
#define INPUT(H)                                                                                   \
  {                                                                                                \
    d.io_port_##H##_request = req[H];                                                              \
    d.io_port_##H##_amount = amt[H];                                                               \
    d.io_port_##H##_consume = pop[H];                                                              \
    d.io_port_##H##_flush = (flush >> H) & 1;                                                      \
    d.io_port_##H##_fs = 0;                                                                        \
    d.io_port_##H##_frm = 0;                                                                       \
    d.io_port_##H##_transfers = 0;                                                                 \
    auto fixed = item(H, 16);                                                                      \
    d.io_precise_##H##_valid = precise[H];                                                         \
    d.io_precise_##H##_bits_pc = fixed.pc;                                                         \
    d.io_precise_##H##_bits_raw = fixed.raw;                                                       \
    d.io_precise_##H##_bits_target = fixed.target;                                                 \
    SIXTEEN(SET, H)                                                                                \
  }
    INPUT(0)
    INPUT(1)
    d.eval();
    require(d.io_port_0_credit == credits[0] && d.io_port_1_credit == credits[1], "admission");
    require(d.io_port_0_grants == starts[0] && d.io_port_1_grants == starts[1], "grants");
    require(d.io_port_0_buffered == old[0] && d.io_port_1_buffered == old[1], "order lists");
    require(d.io_stats_buffered == count && d.io_stats_admitted == amt[0] + amt[1] &&
                d.io_stats_decoded == starts[0] + starts[1] &&
                d.io_stats_decodedBoth == bool(starts[0] && starts[1]),
            "meters");
    TEN(CHECK, 0)
    TEN(CHECK, 1)
    tick();
    for (unsigned h = 0; h < 2; h++) {
      if (flush & (1u << h))
        q[h].clear();
      else
        for (unsigned i = 0; i < pop[h]; ++i)
          q[h].pop_front();
    }
  }
#undef INPUT
#undef OUT
#undef CHECK
#undef SET
#undef IN
#undef SIXTEEN
#undef TEN
};
} // namespace

int main(int argc, char **argv) {
  Verilated::commandArgs(argc, argv);
  Test t;
  // Immediate bypass, then split service and odd free counts.
  t.reset();
  t.edge({16, 0}, {10, 0}, 0);
  t.edge({0, 16}, {6, 4}, 1);
  t.edge({0, 0}, {0, 0}, 0, 3);
  for (unsigned i = 0; i < 3; i++)
    t.edge({16, 16}, {0, 0}, 0);
  t.edge({16, 16}, {0, 0}, 1);
  t.edge({16, 16}, {3, 2}, 0);
  t.edge({16, 16}, {2, 5}, 1);
  t.edge({16, 16}, {0, 0}, 0);
  t.edge({0, 0}, {0, 5}, 1, 1, 1);
  t.edge({16, 0}, {0, 0}, 0);
  t.edge({16, 0}, {5, 0}, 1, 2, 2);
  t.reset();
  // Drive both index FIFOs past the non-power-of-two wrap several times.
  for (unsigned h = 0; h < 2; h++) {
    t.edge({0, 0}, {0, 0}, 0, 3);
    Pair ask{}, pop{};
    ask[h] = 16;
    for (unsigned i = 0; i < 4; i++)
      t.edge(ask, {0, 0}, h);
    pop[h] = 10;
    for (unsigned i = 0; i < 30; i++)
      t.edge(ask, pop, h);
  }
  std::mt19937_64 rng(0x5eed48u);
  for (unsigned n = 0; n < 4000; n++) {
    unsigned force = n % 137 == 91 ? 1u << (n & 1) : 0;
    unsigned flush = force | (n % 67 == 9 ? 1u << (n & 1) : 0);
    if (n == 2048)
      t.reset();
    // Fix draw order across compilers before invoking either interface.
    const Pair want{unsigned(rng() % 11), unsigned(rng() % 11)};
    const Pair ask{unsigned(rng() % 17), unsigned(rng() % 17)};
    t.edge(ask, want, n & 1, flush, force);
  }
  while (!t.q[0].empty() || !t.q[1].empty())
    t.edge({0, 0}, {10, 10}, 0);
  t.edge({0, 0}, {0, 0}, 0);
  t.require(t.records && t.full && t.odd && t.bypass && t.joint && t.solo && t.isolated &&
                t.resetLive && t.forced && t.blocked,
            "coverage");
  std::cout << "PASS edges=" << t.cycles << " checked=" << t.records << " joint=" << t.joint
            << " ten=" << t.solo << " bypassed=" << t.bypass << " odd=" << t.odd
            << " full=" << t.full << " blocked=" << t.blocked << " isolated=" << t.isolated
            << " precise=" << t.forced << " reset_live=" << t.resetLive << '\n';
  t.d.final();
}
