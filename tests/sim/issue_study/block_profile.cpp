// Licensed under the Solderpad Hardware License v 2.1
// A correct-path sizing proxy. Train immediately after every reference
// packet. No wrong paths, stalls, direction guesses or training latency.
#include <array>
#include <cinttypes>
#include <cstdint>
#include <cstdio>

struct Word { uint32_t pc, inst, rd, value, address, mask, data; };
static_assert(sizeof(Word) == 28);
struct Route {
  uint32_t key = 0, target = 0;
  bool valid = false;
};

int main(int argc, char** argv) {
  if (argc != 2) return 2;
  FILE* f = std::fopen(argv[1], "rb"); // little-endian issue_sim records
  if (!f) return 2;
  std::array<std::array<Route, 128>, 4> tables{};
  uint64_t words = 0, transitions = 0, exits = 0, hit[4]{}, waste[4]{};
  Word previous{}, current{};
  unsigned occupied = 0;
  uint32_t pc = 0;
  // The next PC is needed to classify an edge. The final packet has none.
  for (;;) {
    const auto got = std::fread(&current, 1, sizeof current, f);
    if (!got) break;
    if (got != sizeof current) return 3;
    ++words;
    const bool exit = current.pc != previous.pc + 4;
    if (occupied && (exit || occupied == 4)) {
      ++transitions;
      exits += exit;
      for (int k = 0; k < 4; ++k) {
        auto& entry = tables[k][(pc >> 2) & ((16u << k) - 1)];
        const bool match = entry.valid && entry.key == pc;
        hit[k] += match && exit && entry.target == current.pc;
        waste[k] += match && !exit;
        if (exit) entry = {pc, current.pc, true};
        else if (match) entry = {};
      }
      occupied = 0;
    }
    if (!occupied) pc = current.pc;
    ++occupied;
    previous = current;
  }
  if (std::ferror(f) || !words || std::fclose(f)) return 3;
  std::printf("%" PRIu64 ",%" PRIu64 ",%" PRIu64, words, transitions, exits);
  for (int k = 0; k < 4; ++k)
    std::printf(",%" PRIu64 ",%" PRIu64, hit[k], waste[k]);
  std::puts("");
}
